package mcv.mcvfog.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The map has a sheet of stained glass far up in the sky (background and letters of the minimap). It is no roof: without this, rain and
 * snow of every weather mod end on top of it and Indoor takes the streets below for rooms. All of them ask for this height.
 */
@Mixin(Level.class)
abstract class SkyGlassMixin {
    /** Above every building (the dome ends near 245), below the sheet (274). */
    private static final int SKY = 250;

    @Inject(method = "getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I", at = @At("RETURN"), cancellable = true)
    private void mcvfog$belowSkyGlass(Heightmap.Types type, int x, int z, CallbackInfoReturnable<Integer> cir) {
        if (cir.getReturnValueI() <= SKY || type != Heightmap.Types.MOTION_BLOCKING && type != Heightmap.Types.MOTION_BLOCKING_NO_LEAVES) return;
        // Weather mods ask from chunk build threads while the server thread changes blocks (round reset): a section read can then
        // fail with MissingPaletteEntryException, which crashed the game. The height of the heightmap stays in that case.
        try {
            belowSheet(type, x, z, cir);
        } catch (RuntimeException raced) {
        }
    }

    private void belowSheet(Heightmap.Types type, int x, int z, CallbackInfoReturnable<Integer> cir) {
        Level self = (Level) (Object) this;
        var pos = new BlockPos.MutableBlockPos(x, cir.getReturnValueI() - 1, z);
        var chunk = self.getChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
        if (!(chunk.getBlockState(pos).getBlock() instanceof StainedGlassBlock)) return;
        int y = SKY, min = self.getMinBuildHeight();
        while (y >= min) {
            if (chunk.getSection(chunk.getSectionIndex(y)).hasOnlyAir()) y = (y & ~15) - 1; // empty sections cost nothing, this runs often
            else if (type.isOpaque().test(chunk.getBlockState(pos.setY(y)))) break;
            else y--;
        }
        cir.setReturnValue(y + 1);
    }
}
