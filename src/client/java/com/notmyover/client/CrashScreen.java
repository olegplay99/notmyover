package com.notmyover.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;

/**
 * The screen shown instead of "Minecraft has crashed!".
 * It explains the cause and offers three ways out:
 *   1. quit the game (automatic in 60 seconds),
 *   2. exit the world (not recommended, may cause bugs),
 *   3. open the logs / crash report for self-diagnosis.
 */
public class CrashScreen extends Screen {
	private static final int COL_TITLE = 0xFFFFB347;
	private static final int COL_SUBTITLE = 0xFFB8B8C8;
	private static final int COL_REASON = 0xFFFFE08A;
	private static final int COL_EXCEPTION = 0xFFFF9E9E;
	private static final int COL_TEXT = 0xFFE6E6E6;
	private static final int COL_CULPRIT = 0xFFFFC46B;
	private static final int COL_HINT = 0xFFB8E6B8;
	private static final int COL_MUTED = 0xFF9E9E9E;
	private static final int COL_WARN = 0xFFFF6B6B;

	private final CrashDiagnosis diagnosis;
	private final Path reportFile;

	private Button quitButton;
	private int lastSeconds = -1;

	public CrashScreen(CrashDiagnosis diagnosis, Path reportFile) {
		super(Component.literal("notmyover"));
		this.diagnosis = diagnosis;
		this.reportFile = reportFile;
	}

	@Override
	protected void init() {
		int buttonWidth = Math.min(460, Math.max(200, this.width - 24));
		int buttonX = (this.width - buttonWidth) / 2;
		int buttonY = this.height - 82;

		this.quitButton = this.addRenderableWidget(Button.builder(quitLabel(CrashHandler.secondsRemaining()), button -> CrashHandler.quitGame(this.minecraft))
				.bounds(buttonX, buttonY, buttonWidth, 20)
				.build());
		this.addRenderableWidget(Button.builder(Component.literal("2. Выйти из мира (не рекомендуется — возможны баги)"), button -> CrashHandler.exitWorld(this.minecraft))
				.bounds(buttonX, buttonY + 24, buttonWidth, 20)
				.build());
		this.addRenderableWidget(Button.builder(Component.literal("3. Посмотреть логи (открыть отчёт)"), button -> CrashHandler.openLogs(this.reportFile))
				.bounds(buttonX, buttonY + 48, buttonWidth, 20)
				.build());
		this.lastSeconds = CrashHandler.secondsRemaining();
	}

	private static Component quitLabel(int seconds) {
		return Component.literal("1. Выйти из игры (авто через " + seconds + " с)");
	}

	@Override
	public void tick() {
		super.tick();
		int seconds = CrashHandler.secondsRemaining();
		if (seconds != this.lastSeconds) {
			this.lastSeconds = seconds;
			if (this.quitButton != null) {
				this.quitButton.setMessage(quitLabel(seconds));
			}
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		// Plain dark backdrop: after a crash the world renderer may be in a broken state,
		// so we deliberately do NOT render the world/panorama behind this screen.
		graphics.fill(0, 0, this.width, this.height, 0xF00B0A14);

		int pad = 12;
		int maxWidth = this.width - pad * 2;
		int y = 6;

		graphics.drawCenteredString(this.font, "notmyover — сбой перехвачен, игра жива", this.width / 2, y, COL_TITLE);
		y += 13;
		y = drawWrapped(graphics, "Процесс игры НЕ остановлен. Причина и что делать:", pad, y, maxWidth, COL_SUBTITLE);
		y += 2;

		y = drawWrapped(graphics, "Причина: " + this.diagnosis.categoryTitle, pad, y, maxWidth, COL_REASON);
		y = drawWrapped(graphics, "Исключение: " + this.diagnosis.exceptionLine, pad, y, maxWidth, COL_EXCEPTION);
		y = drawWrapped(graphics, "Место: " + this.diagnosis.locationLine, pad, y, maxWidth, COL_TEXT);
		y = drawWrapped(graphics, this.diagnosis.culpritLine, pad, y, maxWidth, COL_CULPRIT);
		y += 2;
		for (String hint : this.diagnosis.hints) {
			y = drawWrapped(graphics, "• " + hint, pad, y, maxWidth, COL_HINT);
		}
		y = drawWrapped(graphics, "Отчёт: " + (this.reportFile != null ? this.reportFile.toString() : "не сохранён"), pad, y, maxWidth, COL_MUTED);

		int buttonsTop = this.height - 82;
		drawWrapped(graphics,
				"⚠ Выход из мира не рекомендуется: состояние игры повреждено, возможны баги. Если ничего не нажимать — игра закроется сама через 1 минуту.",
				pad, buttonsTop - 24, maxWidth, COL_WARN);

		super.render(graphics, mouseX, mouseY, partialTick);
	}

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		// We paint our own opaque dark backdrop in render(); don't let vanilla's blurred/menu background
		// (which Screen.render() would draw on top of our text) dim or cover it.
	}

	@Override
	public boolean shouldCloseOnEsc() {
		// ESC should not dismiss the crash screen and unpause the broken world.
		return false;
	}

	@Override
	public boolean isPauseScreen() {
		return true;
	}

	/** Draws text wrapped to maxWidth, returns the next free y coordinate. */
	private int drawWrapped(GuiGraphics graphics, String text, int x, int y, int maxWidth, int color) {
		if (text == null) {
			return y;
		}
		for (String paragraph : text.split("\n")) {
			StringBuilder line = new StringBuilder();
			for (String word : paragraph.split(" ")) {
				if (word.isEmpty()) {
					continue;
				}
				String candidate = line.length() == 0 ? word : line + " " + word;
				if (this.font.width(candidate) > maxWidth && line.length() > 0) {
					graphics.drawString(this.font, line.toString(), x, y, color, false);
					y += 10;
					line.setLength(0);
					line.append(word);
				} else {
					line.setLength(0);
					line.append(candidate);
				}
			}
			if (line.length() > 0) {
				graphics.drawString(this.font, line.toString(), x, y, color, false);
				y += 10;
			}
		}
		return y;
	}
}
