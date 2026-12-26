package com.notmyover.client;

import net.minecraft.CrashReport;
import net.minecraft.ReportType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.OutOfMemoryScreen;
import net.minecraft.client.gui.screens.TitleScreen;

import java.awt.Desktop;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Central place for everything that happens when Minecraft is about to crash.
 *
 * Vanilla would save a crash report and call System.exit(-1) (killing the whole process).
 * notmyover intercepts the crash BEFORE that, keeps the process alive, saves the report,
 * analyses it and shows {@link CrashScreen} with the cause and three ways out.
 */
public final class CrashHandler {
	/** If the player does nothing, the game quits automatically after this many seconds. */
	public static final int AUTO_QUIT_SECONDS = 60;

	/** How many consecutive failures with the screen already open before we forcibly leave the world. */
	private static final int FORCE_EXIT_WORLD_AFTER_FAILURES = 3;

	private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss");

	/** True while our crash screen is active. While true, repeated crashes are ignored (no spam, no exit). */
	private static volatile boolean handled = false;
	private static volatile boolean quitting = false;
	private static volatile boolean suppressOomIntercept = false;
	private static volatile boolean autoExitedWorld = false;
	private static volatile long crashTimeMs = 0L;
	private static volatile int consecutiveFailures = 0;
	private static volatile int testTicks = -1;
	private static volatile CrashScreen currentScreen = null;

	private CrashHandler() {
	}

	public static boolean isHandled() {
		return handled;
	}

	/** Used by the setScreen mixin: should a vanilla OutOfMemoryScreen be replaced by ours? */
	public static boolean shouldInterceptOom() {
		return !handled && !suppressOomIntercept && !quitting;
	}

	public static void requestTestCrash() {
		if (!handled) {
			testTicks = 40; // 2 seconds
		}
	}

	public static String statusLine() {
		if (!handled) {
			return "сбоев не перехвачено, всё спокойно.";
		}
		return "сбой перехвачен, до автовыхода из игры осталось " + secondsRemaining() + " с.";
	}

	public static int secondsRemaining() {
		long t = crashTimeMs;
		if (t == 0L) {
			return AUTO_QUIT_SECONDS;
		}
		long elapsed = (System.currentTimeMillis() - t) / 1000L;
		return (int) Math.max(0L, AUTO_QUIT_SECONDS - elapsed);
	}

	/**
	 * Client tick hook: drives the /notmyover test command and the auto-quit countdown.
	 * It lives in the tick event (not only in the screen) so the countdown still works
	 * even if the crash screen itself fails to render because the game state is broken.
	 */
	public static void onClientTick(Minecraft mc) {
		int ticks = testTicks;
		if (ticks > 0) {
			ticks--;
			if (ticks <= 0) {
				testTicks = -1;
				throw new RuntimeException("notmyover: тестовый сбой (команда /notmyover test)");
			}
			testTicks = ticks;
		}
		checkAutoQuit(mc);
	}

	/** Quits the game when the 60-second countdown has run out. Safe to call every tick. */
	public static void checkAutoQuit(Minecraft mc) {
		if (handled && !quitting && crashTimeMs != 0L && secondsRemaining() <= 0) {
			quitGame(mc);
		}
	}

	/**
	 * Called from the Minecraft mixin instead of the vanilla crash handling.
	 *
	 * @param source "tick" (exception in client tick/render, the usual case),
	 *               "delayed" (integrated server crash / delayed crash),
	 *               "emergency" (safety net), "static" (safety net), "oom" (OutOfMemoryError)
	 */
	public static void handle(Minecraft mc, CrashReport report, String source) {
		if (mc == null) {
			return;
		}
		boolean forceExitWorld = false;
		synchronized (CrashHandler.class) {
			if (handled) {
				// We already show the crash screen, but the game keeps failing (for example the world renderer is broken).
				consecutiveFailures++;
				if (consecutiveFailures >= FORCE_EXIT_WORLD_AFTER_FAILURES && !autoExitedWorld && mc.getConnection() != null) {
					autoExitedWorld = true;
					forceExitWorld = true;
				} else {
					return;
				}
			} else {
				handled = true;
				quitting = false;
				autoExitedWorld = false;
				consecutiveFailures = 0;
				crashTimeMs = System.currentTimeMillis();
			}
		}

		if (forceExitWorld) {
			forceExitWorld(mc);
			return;
		}

		boolean success = false;
		try {
			if (report == null) {
				report = new CrashReport("Unexpected error", new RuntimeException("Unknown crash"));
			}
			try {
				mc.fillReport(report);
			} catch (Throwable ignored) {
				// fillReport only adds "friendly" info about the game state; the report is still usable without it.
			}

			NotMyOverClient.LOGGER.error("[notmyover] Перехвачен сбой ({}): процесс игры НЕ останавливается.", source, report.getException());

			Path file = saveReport(mc, report);
			CrashDiagnosis diagnosis = CrashAnalyzer.analyze(report);
			NotMyOverClient.LOGGER.error("[notmyover] Причина: {} | {} | {}", diagnosis.categoryTitle, diagnosis.exceptionLine, diagnosis.culpritLine);
			NotMyOverClient.LOGGER.error("[notmyover] Отчёт сохранён: {}", file);

			CrashScreen screen = new CrashScreen(diagnosis, file);
			currentScreen = screen;
			mc.setScreen(screen);
			success = true;
		} catch (Throwable t) {
			NotMyOverClient.LOGGER.error("[notmyover] Не удалось обработать сбой", t);
		}

		if (!success) {
			// Our own handler failed (e.g. literally no memory left). Fall back to the vanilla OOM screen if that was an OOM.
			handled = false;
			crashTimeMs = 0L;
			if ("oom".equals(source)) {
				suppressOomIntercept = true;
				try {
					mc.setScreen(new OutOfMemoryScreen());
				} catch (Throwable ignored) {
				} finally {
					suppressOomIntercept = false;
				}
			}
		}
	}

	/**
	 * The crash screen is already open, yet the game throws again and again during tick/render
	 * (which means the world renderer itself is broken and the screen can never be drawn on top).
	 * In that case leave the world automatically and show the crash screen on the title screen.
	 * The game process keeps running and the player still gets the cause + the three options.
	 */
	private static void forceExitWorld(Minecraft mc) {
		NotMyOverClient.LOGGER.warn("[notmyover] Сбои продолжаются уже с открытым экраном — принудительно выхожу из мира, чтобы экран сбоя смог отрисоваться.");
		try {
			if (mc.getConnection() != null) {
				mc.disconnect(new TitleScreen());
			}
		} catch (Throwable t) {
			NotMyOverClient.LOGGER.warn("[notmyover] disconnect() не сработал, пробую clearClientLevel()", t);
			try {
				mc.clearClientLevel(new TitleScreen());
			} catch (Throwable t2) {
				NotMyOverClient.LOGGER.error("[notmyover] Не удалось выйти из мира", t2);
			}
		}
		try {
			CrashScreen screen = currentScreen;
			if (screen == null) {
				screen = new CrashScreen(CrashAnalyzer.analyze(new CrashReport("Unexpected error", new RuntimeException("Unknown crash"))),
						mc.gameDirectory.toPath().resolve("logs").resolve("latest.log"));
				currentScreen = screen;
			}
			mc.setScreen(screen);
		} catch (Throwable t) {
			NotMyOverClient.LOGGER.error("[notmyover] Не удалось показать экран сбоя после выхода из мира", t);
		}
	}

	private static Path saveReport(Minecraft mc, CrashReport report) {
		try {
			Path dir = mc.gameDirectory.toPath().resolve("crash-reports");
			Files.createDirectories(dir);
			Path file = dir.resolve("notmyover-" + FILE_TIME.format(LocalDateTime.now()) + ".txt");
			String text = report.getFriendlyReport(ReportType.CRASH);
			Files.writeString(file, text, StandardCharsets.UTF_8);
			return file;
		} catch (Throwable t) {
			NotMyOverClient.LOGGER.warn("[notmyover] Не удалось сохранить отчёт, открою latest.log", t);
			return mc.gameDirectory.toPath().resolve("logs").resolve("latest.log");
		}
	}

	/** Option 1: quit the game (also triggered automatically when the countdown reaches zero). */
	public static void quitGame(Minecraft mc) {
		if (quitting) {
			return;
		}
		quitting = true;
		NotMyOverClient.LOGGER.info("[notmyover] Выход из игры ({}).", secondsRemaining() <= 0 ? "автоматически через 60 с" : "по выбору игрока");
		try {
			mc.stop(); // ends the main loop normally; Minecraft.destroy() cleans everything up
		} catch (Throwable t) {
			Runtime.getRuntime().halt(0);
		}
	}

	/** Option 2: leave the world and return to the title screen, keeping the game process alive. */
	public static void exitWorld(Minecraft mc) {
		NotMyOverClient.LOGGER.info("[notmyover] Выход из мира по выбору игрока (не рекомендуется: возможны баги).");
		try {
			if (mc.getConnection() != null) {
				mc.disconnect(new TitleScreen());
			} else {
				mc.setScreen(new TitleScreen());
			}
		} catch (Throwable t) {
			NotMyOverClient.LOGGER.warn("[notmyover] disconnect() не сработал, пробую clearClientLevel()", t);
			try {
				mc.clearClientLevel(new TitleScreen());
			} catch (Throwable t2) {
				NotMyOverClient.LOGGER.error("[notmyover] Не удалось выйти из мира", t2);
			}
		}
		reset();
	}

	/** Option 3: open the saved crash report (or latest.log) in the system text viewer. */
	public static void openLogs(Path file) {
		try {
			if (file == null || !Files.exists(file)) {
				NotMyOverClient.LOGGER.warn("[notmyover] Файл логов не найден: {}", file);
				return;
			}
			try {
				if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
					Desktop.getDesktop().open(file.toFile());
					return;
				}
			} catch (Throwable ignored) {
			}
			new ProcessBuilder("notepad.exe", file.toAbsolutePath().toString()).start();
		} catch (Throwable t) {
			NotMyOverClient.LOGGER.warn("[notmyover] Не удалось открыть логи: {}", file, t);
		}
	}

	private static void reset() {
		synchronized (CrashHandler.class) {
			handled = false;
			quitting = false;
			autoExitedWorld = false;
			consecutiveFailures = 0;
			crashTimeMs = 0L;
			currentScreen = null;
		}
	}
}
