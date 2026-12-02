package es.spectral.menu.mixin;

import java.util.List;
import java.util.UUID;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

import es.spectral.menu.ChatHeads;
import es.spectral.menu.Compat;

@Mixin(ChatComponent.class)
public abstract class ChatComponentMixin {

    @Shadow @Final private List<GuiMessage<FormattedCharSequence>> trimmedMessages;

    private int espectral$preSize;
    private UUID espectral$addingSender;
    private GuiMessage<FormattedCharSequence> espectral$renderingLine;

    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;IIZ)V", at = @At("HEAD"))
    private void espectral$beforeAdd(Component component, int chatLineId, int updateCounter,
            boolean displayOnly, CallbackInfo ci) {
        espectral$preSize = this.trimmedMessages.size();
        UUID sender = ChatHeads.takePendingSender();
        if (sender == null && component != null) {
            sender = ChatHeads.senderForText(component.getString());
        }
        espectral$addingSender = sender;
    }

    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;IIZ)V", at = @At("RETURN"))
    private void espectral$afterAdd(Component component, int chatLineId, int updateCounter,
            boolean displayOnly, CallbackInfo ci) {
        UUID sender = espectral$addingSender;
        espectral$addingSender = null;
        if (sender == null) {
            return;
        }
        int added = this.trimmedMessages.size() - espectral$preSize;
        if (added > 0) {
            int firstLineIdx = Math.min(added - 1, this.trimmedMessages.size() - 1);
            if (firstLineIdx >= 0) {
                ChatHeads.mapFirstLine(sender, this.trimmedMessages.get(firstLineIdx));
            }
        }
    }

    @SuppressWarnings("unchecked")
    @Redirect(method = "render",
            at = @At(value = "INVOKE", target = "Ljava/util/List;get(I)Ljava/lang/Object;"))
    private Object espectral$captureLine(List<?> list, int index) {
        Object item = list.get(index);
        if (list == this.trimmedMessages && item instanceof GuiMessage) {
            espectral$renderingLine = (GuiMessage<FormattedCharSequence>) item;
        }
        return item;
    }

    @Redirect(method = "render",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Font;drawShadow(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/util/FormattedCharSequence;FFI)I"))
    private int espectral$drawWithHead(Font font, PoseStack poseStack, FormattedCharSequence seq,
            float x, float y, int color) {
        GuiMessage<FormattedCharSequence> line = espectral$renderingLine;
        espectral$renderingLine = null;
        float drawX = x;
        if (line != null) {
            ResourceLocation skin = ChatHeads.skinForContent(line);
            if (skin != null) {
                float alpha = ((color >>> 24) & 0xFF) / 255.0F;
                Compat.drawChatHead(poseStack, skin, (int) x, (int) y, alpha);
                drawX += ChatHeads.SHIFT;
            }
        }
        return font.drawShadow(poseStack, seq, drawX, y, color);
    }
}
