package dev.bamboo;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class BambooMod implements ClientModInitializer {
    private static final int LIMIT = 4096, DELAY = 4;
    private BlockPos first, second;
    private static BlockPos awaiting;
    private static boolean confirmed, rejected;
    private long deadline;
    private BlockPos aimed;
    private void aim(Vec3d point) {
        Vec3d d = point.subtract(mc.player.getEyePos());
        float yaw = (float)Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float)-Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        float dy = net.minecraft.util.math.MathHelper.wrapDegrees(yaw - mc.player.getYaw());
        float dp = pitch - mc.player.getPitch();
        mc.player.setYaw(mc.player.getYaw() + net.minecraft.util.math.MathHelper.clamp(dy, -6.0f, 6.0f));
        mc.player.setPitch(net.minecraft.util.math.MathHelper.clamp(mc.player.getPitch() + net.minecraft.util.math.MathHelper.clamp(dp, -6.0f, 6.0f), -90.0f, 90.0f));
    }
    public static void serverUpdate(BlockPos pos, net.minecraft.block.BlockState state) {
        if (pos.equals(awaiting)) { confirmed = state.isOf(Blocks.BAMBOO) || state.isOf(Blocks.BAMBOO_SAPLING); rejected = !confirmed; }
    }
    private ClientWorld world;
    private final List<BlockPos> pending = new ArrayList<>();
    private boolean running;
    private int cooldown, attempts, skipped;
    private final MinecraftClient mc = MinecraftClient.getInstance();

    @Override public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> {
            dispatcher.register(literal("bam1").executes(c -> mark(true)));
            dispatcher.register(literal("bam2").executes(c -> mark(false)));
            dispatcher.register(literal("bam")
                .then(literal("github").executes(c -> { mc.player.sendMessage(Text.literal("GitHub: https://github.com/anistatana112-svg/BambooMod").styled(style -> style.withClickEvent(new net.minecraft.text.ClickEvent.OpenUrl(java.net.URI.create("https://github.com/anistatana112-svg/BambooMod"))).withUnderline(true)), false); return 1; }))
                .then(literal("start").executes(c -> start()))
                .then(literal("stop").executes(c -> { stop("Остановлено."); return 1; }))
                .then(literal("clear").executes(c -> { reset(); msg("Выделение сброшено."); return 1; }))
                .then(literal("status").executes(c -> { msg("Углы: " + first + " / " + second + "; активно: " + running + "; осталось: " + pending.size()); return 1; })));
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }
    private void msg(String text) {
        if (mc.player != null) mc.player.sendMessage(Text.literal("[BambooMod] " + text), false);
    }
    private int error(String text) { msg(text); return 0; }
    private void reset() { running = false; awaiting = null; aimed = null; pending.clear(); first = null; second = null; }
    private void syncWorld() { if (world != mc.world) { reset(); world = mc.world; } }
    private void stop(String reason) { running = false; awaiting = null; aimed = null; pending.clear(); msg(reason); }
    private int mark(boolean one) {
        syncWorld();
        if (world == null || !(mc.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK)
            return error("Наведите прицел на блок грунта.");
        BlockPos pos = hit.getBlockPos().toImmutable();
        BlockPos other = one ? second : first;
        if (other != null && other.getY() != pos.getY()) return error("Углы должны быть на одинаковом уровне Y. Используйте /bam clear для сброса.");
        running = false; awaiting = null; aimed = null; pending.clear();
        if (one) first = pos; else second = pos;
        msg("Угол " + (one ? 1 : 2) + ": " + pos.toShortString()); return 1;
    }
    private int start() {
        syncWorld();
        if (running) return error("Посадка уже запущена.");
        if (world == null || mc.player == null || first == null || second == null) return error("Сначала задайте оба угла.");
        if (first.getY() != second.getY()) return error("Разные уровни Y.");
        long width = Math.abs((long) first.getX() - second.getX()) + 1;
        long depth = Math.abs((long) first.getZ() - second.getZ()) + 1;
        if (width > LIMIT || depth > LIMIT || width * depth > LIMIT) return error("Максимум " + LIMIT + " блоков.");
        if (!mc.player.getMainHandStack().isOf(Items.BAMBOO)) return error("Возьмите бамбук в основную руку.");
        pending.clear();
        for (int x = Math.min(first.getX(), second.getX()); x <= Math.max(first.getX(), second.getX()); x++)
            for (int z = Math.min(first.getZ(), second.getZ()); z <= Math.max(first.getZ(), second.getZ()); z++)
                pending.add(new BlockPos(x, first.getY(), z));
        aimed = null; running = true; cooldown = attempts = skipped = 0;
        msg("Запущено: " + pending.size() + " мест. Подходите к недоступным участкам."); return 1;
    }
    private void tick(MinecraftClient client) {
        syncWorld();
        if (!running || world == null || mc.player == null || mc.interactionManager == null) return;
        if (!mc.player.isAlive() || mc.player.isSpectator()) { stop("Посадка прекращена."); return; }
        if (awaiting != null) {
            if (rejected || (!confirmed && System.nanoTime() >= deadline)) { stop("Сервер не подтвердил посадку. /bam start для повтора."); return; }
            if (!confirmed) return;
            awaiting = null; cooldown = DELAY;
        }
        if (!mc.player.getMainHandStack().isOf(Items.BAMBOO)) { stop("Бамбук закончился или убран из руки."); return; }
        if (mc.currentScreen != null || mc.player.isUsingItem()) return;
        if (cooldown > 0) { cooldown--; return; }
        Vec3d eye = mc.player.getEyePos();
        double range = mc.player.getBlockInteractionRange();
        Iterator<BlockPos> it = pending.iterator();
        while (it.hasNext()) {
            BlockPos ground = it.next();
            Vec3d top = Vec3d.ofCenter(ground).add(0, 0.5, 0);
            if (eye.squaredDistanceTo(top) > range * range) continue;
            if (!world.isChunkLoaded(ground.getX() >> 4, ground.getZ() >> 4)) continue;
            BlockPos plant = ground.up();
            if (!world.getBlockState(plant).isAir() || !Blocks.BAMBOO_SAPLING.getDefaultState().canPlaceAt(world, plant)) {
                it.remove(); skipped++; continue;
            }
            BlockHitResult hit = world.raycast(new RaycastContext(eye, top.add(0, -0.001, 0), RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
            if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(ground) || hit.getSide() != Direction.UP) continue;
            if (!ground.equals(aimed)) {
                aim(top);
                aimed = ground;
                return;
            }
            if (!(mc.crosshairTarget instanceof BlockHitResult actual) || actual.getType() != HitResult.Type.BLOCK || !actual.getBlockPos().equals(ground) || actual.getSide() != Direction.UP) {
                aim(top);
                return;
            }
            aimed = null;
            cooldown = DELAY - 1;
            it.remove(); attempts++;
            awaiting = plant; confirmed = rejected = false; deadline = System.nanoTime() + 5_000_000_000L;
            if (mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, actual).isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
            else { stop("Взаимодействие отклонено."); return; }
            break;
        }
        if (awaiting == null && !pending.isEmpty()) { stop("Нет доступных мест. Подойдите к участку и используйте /bam start."); return; }
        if (awaiting == null && pending.isEmpty()) stop("Обход завершён. Попыток: " + attempts + ", пропущено: " + skipped + ". Сервер подтверждает посадку самостоятельно.");
    }
}
