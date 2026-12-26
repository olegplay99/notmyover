package com.notmyover.client;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.CrashReport;

import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Figures out what crashed and which mod (if any) is probably to blame.
 * Everything here is defensive: if the analysis itself fails, the crash handler still works.
 */
public final class CrashAnalyzer {
	private static final Set<String> EXCLUDED_MODS = Set.of("minecraft", "fabricloader", "java", "notmyover");

	private static final String[] EXCLUDED_PACKAGE_PREFIXES = {
			"java.", "javax.", "jdk.", "sun.", "com.sun.",
			"net.minecraft.", "com.mojang.",
			"org.lwjgl.", "it.unimi.", "io.netty.", "org.apache.", "com.google.", "org.slf4j.",
			"org.objectweb.asm.", "org.spongepowered.",
			"net.fabricmc.loader.", "net.fabricmc.mappingio.", "net.fabricmc.accesswidener."
	};

	private record ModRoot(Path path, String id, String name) {
	}

	private record ModHit(String name, String id) {
	}

	private static List<ModRoot> roots;

	private CrashAnalyzer() {
	}

	public static CrashDiagnosis analyze(CrashReport report) {
		Throwable main = report.getException();
		if (main == null) {
			main = new RuntimeException("Unknown error (crash report has no exception)");
		}
		String reportTitle = report.getTitle() == null ? "?" : report.getTitle();

		List<Throwable> chain = buildChain(main);
		Throwable root = chain.get(chain.size() - 1);

		// ---- category + hints ----
		Category category = classify(report, chain, main);
		List<String> hints = new ArrayList<>(category.hints);

		// ---- culprit mods ----
		Map<String, ModHit> hits = findMods(chain);
		String culpritLine;
		if (hits.isEmpty()) {
			culpritLine = "Виновник: не определён — в стеке нет модов (конфликт модов или ошибка ванильной игры).";
			hints.add("В стеке вызовов нет ни одного мода: смотри отчёт и latest.log, там может быть подсказка.");
		} else {
			StringBuilder sb = new StringBuilder(hits.size() == 1 ? "Вероятный виновник: " : "Возможные виновники: ");
			int i = 0;
			for (ModHit hit : hits.values()) {
				if (i++ > 0) {
					sb.append(", ");
				}
				sb.append(hit.name).append(" (").append(hit.id).append(")");
			}
			if (hits.size() > 1) {
				sb.append(". Первый в списке — самый вероятный.");
			}
			culpritLine = sb.toString();
		}

		// ---- technical details ----
		String exceptionLine = root.getClass().getName() + (root.getMessage() != null ? ": " + root.getMessage() : "");
		StackTraceElement[] rootTrace = root.getStackTrace().length > 0 ? root.getStackTrace() : main.getStackTrace();
		String locationLine = rootTrace.length > 0 ? formatFrame(rootTrace[0]) : "стек пуст";
		List<String> frames = new ArrayList<>();
		for (int i = 0; i < Math.min(rootTrace.length, 5); i++) {
			frames.add(formatFrame(rootTrace[i]));
		}
		if (root != main && main.getStackTrace().length > 0) {
			frames.add("...");
			for (int i = 0; i < Math.min(main.getStackTrace().length, 2); i++) {
				frames.add(formatFrame(main.getStackTrace()[i]));
			}
		}

		return new CrashDiagnosis(
				category.title,
				truncate(exceptionLine, 180),
				truncate(locationLine, 140),
				culpritLine,
				hints,
				frames,
				reportTitle
		);
	}

	// ------------------------------------------------------------------
	// Categories
	// ------------------------------------------------------------------

	private record Category(String title, List<String> hints) {
	}

	private static Category classify(CrashReport report, List<Throwable> chain, Throwable main) {
		long maxMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
		long usedMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L);

		StringBuilder names = new StringBuilder();
		StringBuilder messages = new StringBuilder();
		for (Throwable t : chain) {
			names.append(t.getClass().getName()).append(' ');
			if (t.getMessage() != null) {
				messages.append(t.getMessage()).append(' ');
			}
		}
		String text = names + " " + messages;
		String lower = text.toLowerCase();

		// Out of memory
		if (report.getTitle() != null && report.getTitle().equalsIgnoreCase("Out of memory")
				|| text.contains("OutOfMemoryError") || main instanceof OutOfMemoryError) {
			return new Category("Не хватило памяти (OutOfMemoryError)", List.of(
					"Игре не хватило оперативной памяти (использовано ~" + usedMb + " МБ из " + maxMb + " МБ).",
					"Закрой лишние программы (браузер, Discord и т.п.) и проверь размер файла подкачки.",
					"Подбери -Xmx в лаунчере под свою RAM: слишком маленький heap даёт фризы, слишком большой — краши всей JVM."
			));
		}

		// Mixin problems
		if (lower.contains("mixin") || names.indexOf("org.spongepowered.asm") >= 0
				|| text.contains("InvalidMixinException") || text.contains("MixinApplyError")
				|| text.contains("MixinTransformerError") || text.contains("MixinException")) {
			return new Category("Конфликт миксинов (моды меняют один и тот же код)", List.of(
					"Миксин одного из модов не смог примениться или упал при выполнении.",
					"Обнови мод-виновника и общие библиотеки (Fabric API, cloth-config, malilib, balm и т.п.) или убери конфликтующий мод."
			));
		}

		// Version / linkage issues
		if (lower.contains("nosuchmethoderror") || lower.contains("nosuchfielderror")
				|| lower.contains("noclassdeffounderror") || lower.contains("classnotfoundexception")
				|| lower.contains("abstractmethoderror") || lower.contains("incompatibleclasschangeerror")
				|| lower.contains("verifyerror") || lower.contains("unsupportedclassversionerror")
				|| lower.contains("linkageerror")) {
			return new Category("Несовместимость версий модов или не хватает библиотеки", List.of(
					"Один из модов обращается к классу или методу, которого нет в этой версии Minecraft, Fabric API или другого мода.",
					"Проверь, что все моды собраны под Minecraft 1.21.1 и совместимы; обнови или убери мод-виновника."
			));
		}

		if (lower.contains("stackoverflowerror")) {
			return new Category("Бесконечная рекурсия (StackOverflowError)", List.of(
					"Скорее всего, два мода вызывают друг друга по кругу или в моде зациклился вызов.",
					"Отключи моды из списка виновников и проверь, уйдёт ли ошибка."
			));
		}

		if (lower.contains("concurrentmodificationexception")) {
			return new Category("Одновременное изменение списка (ConcurrentModificationException)", List.of(
					"Баг в одном из модов: он меняет коллекцию во время её обхода.",
					"Обнови мод-виновника; если не помогает — убери его из папки mods."
			));
		}

		if (lower.contains("nullpointerexception")) {
			return new Category("Ошибка в коде мода (NullPointerException)", List.of(
					"Мод обратился к объекту, которого ещё нет или уже нет.",
					"Обнови мод-виновника; если ошибка повторяется в одном и том же месте — это баг автора мода, пригодится отчёт."
			));
		}

		return new Category("Ошибка в коде игры или мода (" + shortClassName(rootClassOf(chain)) + ")", List.of(
				"Смотри отчёт и latest.log: в стеке ниже видно, какой мод и в каком месте упал.",
				"Попробуй обновить или убрать мод-виновника (или конфликтующую пару модов)."
		));
	}

	private static String rootClassOf(List<Throwable> chain) {
		return chain.get(chain.size() - 1).getClass().getName();
	}

	private static String shortClassName(String fqcn) {
		int i = fqcn.lastIndexOf('.');
		return i >= 0 ? fqcn.substring(i + 1) : fqcn;
	}

	// ------------------------------------------------------------------
	// Throwable chain
	// ------------------------------------------------------------------

	private static List<Throwable> buildChain(Throwable main) {
		List<Throwable> chain = new ArrayList<>();
		Throwable t = main;
		for (int i = 0; i < 16 && t != null; i++) {
			if (chain.contains(t)) {
				break;
			}
			chain.add(t);
			t = t.getCause();
		}
		return chain;
	}

	// ------------------------------------------------------------------
	// Mod resolution: stack frame -> jar/dir -> Fabric mod
	// ------------------------------------------------------------------

	private static Map<String, ModHit> findMods(List<Throwable> chain) {
		Map<String, ModHit> hits = new LinkedHashMap<>();
		// Root cause first: it points at the real origin more often than the wrapper exception.
		for (int ci = chain.size() - 1; ci >= 0 && hits.size() < 4; ci--) {
			StackTraceElement[] trace = chain.get(ci).getStackTrace();
			int limit = Math.min(trace.length, 80);
			for (int i = 0; i < limit && hits.size() < 4; i++) {
				String className = trace[i].getClassName();
				if (isExcludedClass(className)) {
					continue;
				}
				ModRoot mod = resolveMod(className);
				if (mod == null || EXCLUDED_MODS.contains(mod.id)) {
					continue;
				}
				hits.putIfAbsent(mod.id, new ModHit(mod.name, mod.id));
			}
		}
		return hits;
	}

	private static boolean isExcludedClass(String className) {
		for (String prefix : EXCLUDED_PACKAGE_PREFIXES) {
			if (className.startsWith(prefix)) {
				return true;
			}
		}
		return className.contains("$$Lambda") || className.contains("$Lambda$");
	}

	private static List<ModRoot> roots() {
		if (roots == null) {
			List<ModRoot> list = new ArrayList<>();
			try {
				for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
					try {
						String id = mod.getMetadata().getId();
						String name = mod.getMetadata().getName();
						for (Path p : mod.getRootPaths()) {
							list.add(new ModRoot(p.toAbsolutePath().normalize(), id, name));
						}
					} catch (Throwable ignored) {
					}
				}
			} catch (Throwable ignored) {
			}
			roots = list;
		}
		return roots;
	}

	private static ModRoot resolveMod(String className) {
		String resource = className.replace('.', '/') + ".class";
		String urlString = null;
		try {
			ClassLoader loader = Thread.currentThread().getContextClassLoader();
			if (loader == null) {
				loader = CrashAnalyzer.class.getClassLoader();
			}
			URL url = loader.getResource(resource);
			if (url != null) {
				urlString = url.toString();
			}
		} catch (Throwable ignored) {
		}
		if (urlString == null) {
			return null;
		}
		try {
			String path = urlString;
			if (path.startsWith("jar:")) {
				path = path.substring(4);
			}
			int bang = path.indexOf('!');
			if (bang >= 0) {
				path = path.substring(0, bang);
			}
			if (!path.startsWith("file:")) {
				return null;
			}
			Path target = Paths.get(new URI(path)).toAbsolutePath().normalize();
			ModRoot best = null;
			for (ModRoot root : roots()) {
				boolean match = root.path.equals(target)
						|| (Files.isDirectory(root.path) && target.startsWith(root.path));
				if (match && (best == null || root.path.getNameCount() > best.path.getNameCount())) {
					best = root;
				}
			}
			return best;
		} catch (Throwable ignored) {
			return null;
		}
	}

	// ------------------------------------------------------------------
	// Helpers
	// ------------------------------------------------------------------

	private static String formatFrame(StackTraceElement e) {
		return "at " + e.getClassName() + "." + e.getMethodName()
				+ "(" + (e.getFileName() != null ? e.getFileName() : "?") + (e.getLineNumber() >= 0 ? ":" + e.getLineNumber() : "") + ")";
	}

	private static String truncate(String s, int max) {
		if (s.length() <= max) {
			return s;
		}
		return s.substring(0, max - 1) + "…";
	}
}
