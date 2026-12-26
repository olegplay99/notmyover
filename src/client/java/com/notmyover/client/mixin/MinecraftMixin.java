package com.notmyover.client.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.notmyover.client.CrashHandler;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.OutOfMemoryScreen;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;
import java.util.function.Supplier;

/**
 * Replaces the vanilla "save crash report and System.exit(-1)" behaviour with notmyover's crash screen.
 *
 * Vanilla crash paths in Minecraft (1.21.1):
 *   run() loop: try { ... tick/render (runTick) ... }
 *       catch (OutOfMemoryError)           -> setScreen(new OutOfMemoryScreen())
 *       catch (ReportedException e)        -> emergencySaveAndCrash(e.getReport()) -> crash(...) -> System.exit(-1) -> run() RETURNS
 *       catch (Throwable t)                -> emergencySaveAndCrash(new CrashReport(...)) -> crash(...) -> System.exit(-1) -> run() RETURNS
 *   IntegratedServer.onServerCrash(report) -> Minecraft.delayCrashRaw(report) -> handleDelayedCrash() -> crash(...) -> System.exit(-1)
 *
 * So:
 *   1) exceptions from tick/render are caught right around runTick() and swallowed (the loop in run() continues);
 *   2) delayed crashes (integrated server) are intercepted in handleDelayedCrash();
 *   3) emergencySaveAndCrash / static crash are kept as safety nets (they cancel System.exit).
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
	@Shadow
	private Supplier<CrashReport> delayedCrash;

	/** Catch everything thrown by a client tick/frame so Minecraft.run() never reaches its fatal catch blocks. */
	@WrapMethod(method = "runTick(Z)V")
	private void notmyover$wrapRunTick(boolean render, Operation<Void> original) {
		Minecraft self = (Minecraft) (Object) this;
		try {
			original.call(render);
		} catch (Throwable t) {
			CrashReport report;
			try {
				if (t instanceof ReportedException reported) {
					report = reported.getReport();
				} else {
					report = CrashReport.forThrowable(t, "NotMyOver: tick/render error");
				}
			} catch (Throwable fallbackFailure) {
				report = new CrashReport("Unexpected error", t);
			}
			CrashHandler.handle(self, report, "tick");
			CrashHandler.checkAutoQuit(self);
		}
	}

	/** Called at the top of every client loop iteration; vanilla would call Minecraft.crash() -> System.exit(-1). */
	@Inject(method = "handleDelayedCrash()V", at = @At("HEAD"), cancellable = true)
	private void notmyover$handleDelayedCrash(CallbackInfo ci) {
		Supplier<CrashReport> supplier = this.delayedCrash;
		if (supplier != null) {
			this.delayedCrash = null;
			CrashReport report;
			try {
				report = supplier.get();
			} catch (Throwable t) {
				report = new CrashReport("Unexpected error", t);
			}
			if (report != null) {
				CrashHandler.handle((Minecraft) (Object) this, report, "delayed");
			}
		}
		// Always cancel: the vanilla method would terminate the process.
		ci.cancel();
	}

	/** Safety net: vanilla emergency crash path (saves the world and exits the process). */
	@Inject(method = "emergencySaveAndCrash(Lnet/minecraft/CrashReport;)V", at = @At("HEAD"), cancellable = true)
	private void notmyover$emergencySaveAndCrash(CrashReport report, CallbackInfo ci) {
		ci.cancel();
		CrashHandler.handle((Minecraft) (Object) this, report, "emergency");
	}

	/** Safety net: any other caller of the static crash method. */
	@Inject(method = "crash(Lnet/minecraft/client/Minecraft;Ljava/io/File;Lnet/minecraft/CrashReport;)V", at = @At("HEAD"), cancellable = true)
	private static void notmyover$staticCrash(Minecraft mc, File gameDir, CrashReport report, CallbackInfo ci) {
		ci.cancel();
		Minecraft client = mc != null ? mc : Minecraft.getInstance();
		CrashHandler.handle(client, report, "static");
	}

	/** OutOfMemoryError in the client loop: replace the vanilla OOM screen with our crash screen. */
	@Inject(method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true)
	private void notmyover$interceptOomScreen(Screen screen, CallbackInfo ci) {
		if (screen instanceof OutOfMemoryScreen && CrashHandler.shouldInterceptOom()) {
			ci.cancel();
			CrashHandler.handle((Minecraft) (Object) this, new CrashReport("Out of memory", new OutOfMemoryError("Java heap space")), "oom");
		}
	}
}
