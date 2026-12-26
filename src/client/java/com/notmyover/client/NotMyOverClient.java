package com.notmyover.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class NotMyOverClient implements ClientModInitializer {
	public static final String MOD_ID = "notmyover";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitializeClient() {
		// Countdown / auto-quit timer (works even if the crash screen itself fails to render).
		ClientTickEvents.END_CLIENT_TICK.register(CrashHandler::onClientTick);

		// /notmyover test  — simulates a crash to check that notmyover catches it.
		// /notmyover status — shows whether a crash is currently being handled.
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
				ClientCommandManager.literal("notmyover")
						.then(ClientCommandManager.literal("test").executes(context -> {
							CrashHandler.requestTestCrash();
							context.getSource().sendFeedback(Component.literal("[notmyover] Тестовый сбой через 2 секунды..."));
							return 1;
						}))
						.then(ClientCommandManager.literal("status").executes(context -> {
							context.getSource().sendFeedback(Component.literal("[notmyover] " + CrashHandler.statusLine()));
							return 1;
						}))
		));

		LOGGER.info("notmyover loaded: crashes will be caught, the game will NOT be terminated.");
	}
}
