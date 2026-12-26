package local.pvpanalysis;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

class Compat {
    static RenderTarget target(Minecraft mc) { return mc.getMainRenderTarget(); }
    static void chat(LocalPlayer p, Component c) { p.displayClientMessage(c, false); }
}
