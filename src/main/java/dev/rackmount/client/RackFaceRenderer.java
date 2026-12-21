package dev.rackmount.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.rackmount.Rackmount;
import dev.rackmount.content.block.RackStatus;
import dev.rackmount.content.blockentity.ComputeRackBlockEntity;
import dev.rackmount.content.blockentity.MachineRackBlockEntity;
import dev.rackmount.content.blockentity.MachineStatus;
import dev.rackmount.content.blockentity.PatternRackBlockEntity;
import dev.rackmount.content.blockentity.RackBlockEntity;
import dev.rackmount.content.blockentity.ServerSlotState;
import dev.rackmount.content.blockentity.StorageRackBlockEntity;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Draws what is installed in a rack on its four side faces (Phase 23, DESIGN.md §3.3): a blade per
 * server or module in the bays of the face texture, and an LED per bay in its status colour,
 * blinking while it works. Reads only the visual state the rack sent (never ticks; CLAUDE.md rule 4).
 * Faces against a solid block are skipped.
 */
public final class RackFaceRenderer<T extends RackBlockEntity> implements BlockEntityRenderer<T> {

    private static final ResourceLocation LED = ResourceLocation.fromNamespaceAndPath(Rackmount.MOD_ID, "block/rack_led");
    private static final int FULL_BRIGHT = 0xF000F0;
    /** How far in front of the face the blades and LEDs sit (blocks). */
    private static final float BLADE_Z = 0.0015f;
    private static final float LED_Z = 0.003f;

    // Bays as in tools/gen_assets.py: x, y, width, height in texture pixels.
    private static final int[][] BAYS_2X4 = new int[8][];
    private static final int[][] BAYS_3X3 = new int[9][];

    static {
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 4; col++) {
                BAYS_2X4[row * 4 + col] = new int[] {2 + col * 3, 3 + row * 5, 2, 4};
            }
        }
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                BAYS_3X3[row * 3 + col] = new int[] {2 + col * 4, 3 + row * 3, 3, 2};
            }
        }
    }

    static final int GREEN = 0x3CDC5A;
    static final int AMBER = 0xF0AA28;
    static final int RED = 0xE63228;
    static final int CYAN = 0x3CC8E6;
    static final int BLUE = 0x5078F0;

    /** How an LED lights. */
    enum Mode { OFF, STEADY, FLICKER, BLINK, PULSE, DIM }

    /** An LED: colour and how it lights. */
    record Lamp(int rgb, Mode mode) {
        static final Lamp OFF = new Lamp(0, Mode.OFF);
    }

    private final Map<String, ItemStack> icons = new HashMap<>();

    @Override
    public void render(T rack, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        Level level = rack.getLevel();
        byte[] visual = rack.shownVisual();
        if (level == null || visual.length == 0) {
            return;
        }
        BlockPos pos = rack.getBlockPos();
        BlockState state = rack.getBlockState();
        boolean online = !state.hasProperty(RackStatus.PROPERTY) || state.getValue(RackStatus.PROPERTY) == RackStatus.ONLINE;
        long time = level.getGameTime();
        TextureAtlasSprite sprite = Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(LED);
        VertexConsumer out = buffers.getBuffer(RenderType.entityCutout(InventoryMenu.BLOCK_ATLAS));
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos facing = pos.relative(d);
            if (level.getBlockState(facing).isSolidRender(level, facing)) {
                continue; // nobody sees this face
            }
            int faceLight = LevelRenderer.getLightColor(level, facing);
            pose.pushPose();
            pose.translate(0.5, 0.5, 0.5);
            pose.mulPose(Axis.YP.rotationDegrees(-d.toYRot()));
            pose.translate(-0.5, -0.5, -0.5); // now the face is the south one, at z = 1
            Face face = new Face(pose, out, sprite, faceLight);
            if (rack instanceof StorageRackBlockEntity) {
                storage(face, visual, online, pos, time);
            } else if (rack instanceof ComputeRackBlockEntity) {
                compute(face, visual, online, pos, time);
            } else if (rack instanceof PatternRackBlockEntity) {
                patterns(face, visual, online);
            } else if (rack instanceof MachineRackBlockEntity) {
                machine(face, visual, pos, time);
                icon(rack, pose, buffers, faceLight, level);
            }
            pose.popPose();
        }
    }

    // ---- the racks -------------------------------------------------------------------------------

    private static void storage(Face face, byte[] v, boolean online, BlockPos pos, long time) {
        for (int i = 0; i < Math.min(v.length, BAYS_2X4.length); i++) {
            ServerSlotState s = ServerSlotState.byId(v[i]);
            if (s == ServerSlotState.EMPTY) {
                continue;
            }
            int[] b = BAYS_2X4[i];
            face.blade(b[0], b[1], b[2], b[3], 0x6E7480);
            Lamp lamp = !online ? Lamp.OFF : switch (s) {
                case MOUNTED -> new Lamp(GREEN, Mode.STEADY);
                case WAITING -> new Lamp(AMBER, Mode.BLINK);
                case CONFLICT -> new Lamp(RED, Mode.BLINK);
                default -> Lamp.OFF;
            };
            face.led(b[0], b[1] + b[3] - 1, b[2], 1, lamp, pos, i, time);
        }
    }

    private static void compute(Face face, byte[] v, boolean online, BlockPos pos, long time) {
        for (int i = 0; i < Math.min(v.length, BAYS_2X4.length); i++) {
            if (v[i] == 0) {
                continue;
            }
            int[] b = BAYS_2X4[i];
            boolean memory = i < ComputeRackBlockEntity.MEMORY_SLOTS;
            face.blade(b[0], b[1], b[2], b[3], memory ? 0x2E6E3C : 0x4A5466);
            Lamp lamp = !online ? Lamp.OFF : v[i] == 2 ? new Lamp(GREEN, Mode.FLICKER) : new Lamp(GREEN, Mode.DIM);
            face.led(b[0], b[1] + b[3] - 1, b[2], 1, lamp, pos, i, time);
        }
    }

    private static void patterns(Face face, byte[] v, boolean online) {
        for (int i = 0; i < Math.min(v.length, BAYS_3X3.length); i++) {
            if (v[i] == 0) {
                continue;
            }
            int[] b = BAYS_3X3[i];
            face.blade(b[0], b[1], b[2], b[3], online ? 0x78AAF0 : 0x3C5078);
        }
    }

    private static void machine(Face face, byte[] v, BlockPos pos, long time) {
        MachineStatus s = MachineStatus.byId(v[0]);
        if (s == MachineStatus.NO_SERVER) {
            return;
        }
        face.blade(3, 3, 10, 8, 0x50545C);
        face.led(3, 13, 6, 1, lamp(s), pos, 0, time);
    }

    /** A Machine Rack's LED: green working, cyan crafting for a job, amber waiting, red stopped. */
    static Lamp lamp(MachineStatus s) {
        return switch (s) {
            case RUNNING -> new Lamp(GREEN, Mode.FLICKER);
            case CRAFTING -> new Lamp(CYAN, Mode.FLICKER);
            case IDLE -> new Lamp(GREEN, Mode.DIM);
            case SLEEPING -> new Lamp(BLUE, Mode.PULSE);
            case WAKING -> new Lamp(AMBER, Mode.BLINK);
            case NO_RECIPE, OUTPUT_FULL, NO_CHEMICAL, NO_FLUID, NO_TOOLS -> new Lamp(AMBER, Mode.STEADY);
            case NO_POWER, BAD_GROUP, UNKNOWN_TYPE -> new Lamp(RED, Mode.STEADY);
            case OFFLINE, NO_SERVER -> Lamp.OFF;
        };
    }

    /** The simulated machine, flat in the bay. */
    private void icon(T rack, PoseStack pose, MultiBufferSource buffers, int light, Level level) {
        String id = rack.shownIcon();
        if (id.isEmpty()) {
            return;
        }
        ItemStack stack = icons.computeIfAbsent(id, k -> {
            ResourceLocation rl = ResourceLocation.tryParse(k);
            return rl == null ? ItemStack.EMPTY : new ItemStack(BuiltInRegistries.ITEM.get(rl));
        });
        if (stack.isEmpty()) {
            return;
        }
        pose.pushPose();
        pose.translate(8 / 16f, 1 - 7 / 16f, 1 + LED_Z);
        pose.scale(0.42f, 0.42f, 0.01f);
        Minecraft.getInstance().getItemRenderer().renderStatic(stack, ItemDisplayContext.GUI, light, OverlayTexture.NO_OVERLAY,
                pose, buffers, level, 0);
        pose.popPose();
    }

    // ---- drawing ---------------------------------------------------------------------------------

    /** Brightness 0..1 of a lamp now: blinking and flicker differ per rack and bay. */
    static float brightness(Lamp lamp, BlockPos pos, int bay, long time) {
        long seed = pos.asLong() * 31 + bay;
        return switch (lamp.mode()) {
            case OFF -> 0;
            case STEADY -> 1;
            case DIM -> 0.45f;
            case BLINK -> ((time + seed) / 10) % 2 == 0 ? 1 : 0.15f;
            case PULSE -> 0.35f + 0.35f * (float) Math.sin((time + seed) / 12.0);
            case FLICKER -> {
                long h = (seed * 0x9E3779B97F4A7C15L) ^ ((time + (seed & 7)) / 2) * 0xC2B2AE3D27D4EB4FL;
                h ^= h >>> 29;
                yield (h & 3) == 0 ? 0.25f : 1;
            }
        };
    }

    /** Quads on the south face (z = 1) of the current pose, in texture pixels from the top left. */
    private record Face(PoseStack pose, VertexConsumer out, TextureAtlasSprite sprite, int light) {

        void blade(int x, int y, int w, int h, int rgb) {
            quad(x, y, w, h, BLADE_Z, rgb, light);
        }

        void led(int x, int y, int w, int h, Lamp lamp, BlockPos pos, int bay, long time) {
            float b = brightness(lamp, pos, bay, time);
            if (b <= 0) {
                quad(x, y, w, h, LED_Z, 0x1E2024, light); // an unlit LED
                return;
            }
            int r = Math.round(((lamp.rgb() >> 16) & 0xFF) * b);
            int g = Math.round(((lamp.rgb() >> 8) & 0xFF) * b);
            int bl = Math.round((lamp.rgb() & 0xFF) * b);
            quad(x, y, w, h, LED_Z, (r << 16) | (g << 8) | bl, FULL_BRIGHT);
        }

        private void quad(int x, int y, int w, int h, float dz, int rgb, int light) {
            float x0 = x / 16f;
            float x1 = (x + w) / 16f;
            float y0 = 1 - (y + h) / 16f;
            float y1 = 1 - y / 16f;
            float z = 1 + dz;
            int argb = 0xFF000000 | rgb;
            PoseStack.Pose p = pose.last();
            float u0 = sprite.getU0();
            float u1 = sprite.getU1();
            float v0 = sprite.getV0();
            float v1 = sprite.getV1();
            vertex(p, x0, y0, z, argb, u0, v1, light);
            vertex(p, x1, y0, z, argb, u1, v1, light);
            vertex(p, x1, y1, z, argb, u1, v0, light);
            vertex(p, x0, y1, z, argb, u0, v0, light);
        }

        private void vertex(PoseStack.Pose p, float x, float y, float z, int argb, float u, float v, int light) {
            out.addVertex(p, x, y, z).setColor(argb).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(light)
                    .setNormal(p, 0, 0, 1);
        }
    }
}
