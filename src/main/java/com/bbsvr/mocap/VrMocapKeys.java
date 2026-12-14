package com.bbsvr.mocap;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * Registers the record key and ticks the recorder. Vivecraft lists every Minecraft key binding in
 * its controller binding settings, which is how a controller button gets attached to this one.
 */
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

        ClientTickEvents.END_CLIENT_TICK.register((client) ->
        {
            while (toggle.wasPressed())
            {
                VrRecorder.toggle();
            }

            VrRecorder.tick(client);
        });
    }
}
