package org.francium.cybercoreClient.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.TimeUnit;

import static org.lwjgl.opengl.EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT;
import static org.lwjgl.opengl.EXTMemoryObject.glDeleteMemoryObjectsEXT;
import static org.lwjgl.opengl.EXTMemoryObject.glMemoryObjectParameteriEXT;
import static org.lwjgl.opengl.GL11C.GL_TRUE;
import static org.lwjgl.opengl.GL32C.GL_SYNC_FLUSH_COMMANDS_BIT;
import static org.lwjgl.opengl.GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE;
import static org.lwjgl.opengl.GL32C.glClientWaitSync;
import static org.lwjgl.opengl.GL32C.glDeleteSync;
import static org.lwjgl.opengl.GL32C.glFenceSync;

/**
 * Two fixes for GPU-shared frames on Windows that MCEF got only after its last standalone release
 * (upstream commit da88500, shipped in the LiquidBounce add-on it has since become).
 *
 * <p>Chromium draws into the shared texture again as soon as the paint callback returns, and
 * nothing orders that after MCEF's copy of it (chromiumembedded/cef#3755): the copy can catch a
 * torn or an outdated frame. So the callback now waits for the copy to finish.
 *
 * <p>And MCEF deletes the memory object before that copy has even started, which AMD's driver
 * answers with a fault. So it is kept until the copy is done.
 *
 * <p>Every hook is optional, and harmless without the others: the nested MCEF may be replaced with
 * another build, and one that looks different here must not take the game down.
 */
@Mixin(targets = "net.ccbluex.liquidbounce.mcef.cef.WindowsAcceleratedPaintBackend")
public class WindowsAcceleratedPaintBackendMixin {

    @Unique
    private static final long cybercore$COPY_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(1);

    /** The memory object behind the frame being imported, 0 when there is none to look after. */
    @Unique
    private int cybercore$memoryObject = 0;

    /** A D3D11 texture is a dedicated allocation, and the import is required to say so. */
    @ModifyExpressionValue(
            method = "importSharedTexture",
            at = @At(value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/EXTMemoryObject;glCreateMemoryObjectsEXT()I"),
            require = 0
    )
    private int cybercore$markDedicated(int memoryObject) {
        if (memoryObject != 0) {
            glMemoryObjectParameteriEXT(memoryObject, GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE);
        }
        return memoryObject;
    }

    /** Ordinal 1 is the delete right after the texture got its storage; 0 is a failed import. */
    @Redirect(
            method = "importSharedTexture",
            at = @At(value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/EXTMemoryObject;glDeleteMemoryObjectsEXT(I)V",
                    ordinal = 1),
            require = 0
    )
    private void cybercore$keepMemoryObject(int memoryObject) {
        cybercore$deleteKeptMemoryObject();
        cybercore$memoryObject = memoryObject;
    }

    /** No texture came out of it, so there will be no frame to release the memory object with. */
    @Inject(method = "importSharedTexture", at = @At("RETURN"), require = 0)
    private void cybercore$cleanUpFailedImport(CallbackInfoReturnable<?> info) {
        if (info.getReturnValue() == null) {
            cybercore$deleteKeptMemoryObject();
        }
    }

    /** MCEF releases the frame right after issuing the copy, still inside the paint callback. */
    @ModifyArg(
            method = "importFrame",
            at = @At(value = "INVOKE",
                    target = "Lnet/ccbluex/liquidbounce/mcef/cef/AcceleratedPaintFrame;<init>("
                            + "Lcom/mojang/renderpearl/api/textures/GpuTexture;ZLjava/lang/Runnable;)V"),
            index = 2,
            require = 0
    )
    private Runnable cybercore$releaseAfterCopy(Runnable closeTexture) {
        return () -> {
            long fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            glClientWaitSync(fence, GL_SYNC_FLUSH_COMMANDS_BIT, cybercore$COPY_TIMEOUT_NANOS);
            glDeleteSync(fence);
            closeTexture.run();
            cybercore$deleteKeptMemoryObject();
        };
    }

    @Unique
    private void cybercore$deleteKeptMemoryObject() {
        if (cybercore$memoryObject != 0) {
            glDeleteMemoryObjectsEXT(cybercore$memoryObject);
            cybercore$memoryObject = 0;
        }
    }
}
