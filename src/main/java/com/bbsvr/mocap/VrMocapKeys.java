package com.bbsvr.mocap;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/** F8 starts/stops capture; samples are taken at world-render frequency, not only at 20 TPS. */
public class VrMocapKeys implements ClientModInitializer
{
    public static KeyBinding toggle;

    @Override
    public void onInitializeClient()
    {
        toggle = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.bbsvrmocap.toggle",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_F8,
            "key.categories.bbsvrmocap"
        ));

        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register((client) ->
        {
            while (toggle.wasPressed())
            {
                VrRecorder.toggle();
            }
        });

        WorldRenderEvents.START.register((context) -> VrRecorder.captureFrame(MinecraftClient.getInstance()));
    }
}
