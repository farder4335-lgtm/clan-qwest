package com.snowgolemauto;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Predicate;

/**
 * Snow Golem Auto (client-side only).
 *
 * Key 1: builds a snow golem (2 snow blocks + a pumpkin) on the block you look at, then kills it.
 * Key 2: shears the pumpkin off the nearest snow golem.
 */
public class SnowGolemAutoClient implements ClientModInitializer {
	public static final String MOD_ID = "snow_golem_auto";

	private enum Phase {
		IDLE, BASE, MIDDLE, HEAD, WAIT_SPAWN, KILL
	}

	private static final int TIMEOUT_TICKS = 30;
	/** Pause (ticks, 20 per second) between building steps. */
	private static final int STEP_DELAY = 12;
	/** Pause (ticks) before the first hit and between hits. */
	private static final int HIT_DELAY = 8;

	private static final Predicate<ItemStack> SNOW = s -> s.is(Items.SNOW_BLOCK);
	private static final Predicate<ItemStack> PUMPKIN = s -> s.is(Items.CARVED_PUMPKIN) || s.is(Items.JACK_O_LANTERN);
	private static final Predicate<ItemStack> SHEARS = s -> s.is(Items.SHEARS);
	private static final Predicate<ItemStack> SWORD = s -> s.is(ItemTags.SWORDS);

	private KeyMapping keyBuildKill;
	private KeyMapping keyShear;

	private Phase phase = Phase.IDLE;
	private BlockPos ground;
	private BlockPos base;
	private Entity golem;
	private int timer;
	private int cooldown;

	private Method interactMethod;
	private boolean interactLookedUp;

	@Override
	public void onInitializeClient() {
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));

		keyBuildKill = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.snow_golem_auto.build_kill", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, category));
		keyShear = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.snow_golem_auto.shear", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, category));

		ClientTickEvents.START_CLIENT_TICK.register(this::onTick);
	}

	private void onTick(Minecraft mc) {
		LocalPlayer player = mc.player;
		boolean build = false;
		boolean shear = false;
		while (keyBuildKill.consumeClick()) build = true;
		while (keyShear.consumeClick()) shear = true;

		if (player == null || mc.level == null || mc.gameMode == null) {
			reset();
			return;
		}
		if (mc.gui.screen() != null) {
			if (phase != Phase.IDLE) {
				reset();
			}
			return;
		}

		if (shear) {
			reset();
			shearNearest(mc, player);
			return;
		}
		if (build) {
			if (phase != Phase.IDLE) {
				reset(); // pressing again cancels a running build
			} else {
				startBuild(mc, player);
			}
			return;
		}

		if (cooldown > 0) {
			cooldown--;
			return;
		}

		switch (phase) {
			case BASE -> placeBase(mc, player);
			case MIDDLE -> placeMiddle(mc, player);
			case HEAD -> placeHead(mc, player);
			case WAIT_SPAWN -> waitSpawn(mc, player);
			case KILL -> kill(mc, player);
			default -> {
			}
		}
	}

	// ---------------------------------------------------------------- build

	private void startBuild(Minecraft mc, LocalPlayer player) {
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getViewVector(1.0F).scale(player.blockInteractionRange()));
		BlockHitResult hit = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
				ClipContext.Fluid.NONE, player));
		if (hit.getType() != HitResult.Type.BLOCK) {
			message(player, Component.translatable("snow_golem_auto.look_at_block"));
			return;
		}

		BlockPos groundPos = hit.getBlockPos();
		// A replaceable block (snow layer, grass, ...) is replaced by the first snow block,
		// so the golem is built in its place; otherwise it is built on top of the block.
		boolean replaceable = mc.level.getBlockState(groundPos).canBeReplaced();
		BlockPos basePos = replaceable ? groundPos : groundPos.above();
		for (int i = 0; i < 3; i++) {
			if (!mc.level.getBlockState(basePos.above(i)).canBeReplaced()) {
				message(player, Component.translatable("snow_golem_auto.no_space"));
				return;
			}
		}

		if (countItems(player, SNOW) < 2) {
			message(player, Component.translatable("snow_golem_auto.missing",
					Component.translatable("snow_golem_auto.snow_blocks")));
			return;
		}
		if (countItems(player, PUMPKIN) < 1) {
			message(player, Component.translatable("snow_golem_auto.missing",
					Component.translatable("snow_golem_auto.pumpkin")));
			return;
		}

		ground = groundPos;
		base = basePos;
		golem = null;
		timer = 0;
		phase = Phase.BASE;
	}

	private void placeBase(Minecraft mc, LocalPlayer player) {
		if (!select(mc, player, SNOW)) {
			fail(player, "snow_golem_auto.missing", Component.translatable("snow_golem_auto.snow_blocks"));
			return;
		}
		clickTopFace(mc, player, ground);
		timer = 0;
		cooldown = STEP_DELAY;
		phase = Phase.MIDDLE;
	}

	private void placeMiddle(Minecraft mc, LocalPlayer player) {
		if (!mc.level.getBlockState(base).is(Blocks.SNOW_BLOCK)) {
			waitOrFail(player);
			return;
		}
		if (!select(mc, player, SNOW)) {
			fail(player, "snow_golem_auto.missing", Component.translatable("snow_golem_auto.snow_blocks"));
			return;
		}
		clickTopFace(mc, player, base);
		timer = 0;
		cooldown = STEP_DELAY;
		phase = Phase.HEAD;
	}

	private void placeHead(Minecraft mc, LocalPlayer player) {
		if (!mc.level.getBlockState(base.above()).is(Blocks.SNOW_BLOCK)) {
			waitOrFail(player);
			return;
		}
		if (!select(mc, player, PUMPKIN)) {
			fail(player, "snow_golem_auto.missing", Component.translatable("snow_golem_auto.pumpkin"));
			return;
		}
		clickTopFace(mc, player, base.above());
		timer = 0;
		cooldown = STEP_DELAY;
		phase = Phase.WAIT_SPAWN;
	}

	private void waitSpawn(Minecraft mc, LocalPlayer player) {
		Entity found = nearestGolem(mc, new AABB(base).inflate(3.0, 2.0, 3.0), Vec3.atCenterOf(base));
		if (found != null) {
			golem = found;
			timer = 0;
			phase = Phase.KILL;
			cooldown = HIT_DELAY;
			select(mc, player, SWORD); // best effort: a sword kills faster, otherwise stay with the current item
			return;
		}
		if (++timer > TIMEOUT_TICKS) {
			fail(player, "snow_golem_auto.not_spawned");
		}
	}

	// ----------------------------------------------------------------- kill

	private void kill(Minecraft mc, LocalPlayer player) {
		if (golem == null || !golem.isAlive() || golem.isRemoved()) {
			message(player, Component.translatable("snow_golem_auto.killed"));
			reset();
			return;
		}

		Vec3 eye = player.getEyePosition();
		double reach = player.entityInteractionRange();
		if (golem.getBoundingBox().distanceToSqr(eye) > reach * reach) {
			if (++timer > TIMEOUT_TICKS) {
				fail(player, "snow_golem_auto.too_far");
			}
			return;
		}
		timer = 0;

		faceEntity(player, golem);
		if (player.getAttackStrengthScale(0.0F) >= 1.0F) {
			mc.gameMode.attack(player, golem);
			player.swing(InteractionHand.MAIN_HAND);
			cooldown = HIT_DELAY;
		}
	}

	// ---------------------------------------------------------------- shear

	private void shearNearest(Minecraft mc, LocalPlayer player) {
		double reach = player.entityInteractionRange();
		AABB box = player.getBoundingBox().inflate(reach + 1.0);
		Entity target = nearestGolem(mc, box, player.getEyePosition());
		if (target == null) {
			message(player, Component.translatable("snow_golem_auto.no_golem"));
			return;
		}
		if (target.getBoundingBox().distanceToSqr(player.getEyePosition()) > reach * reach) {
			message(player, Component.translatable("snow_golem_auto.too_far"));
			return;
		}
		if (!select(mc, player, SHEARS)) {
			message(player, Component.translatable("snow_golem_auto.missing",
					Component.translatable("snow_golem_auto.shears")));
			return;
		}

		faceEntity(player, target);
		interactEntity(mc, player, target);
		player.swing(InteractionHand.MAIN_HAND);
		message(player, Component.translatable("snow_golem_auto.sheared"));
	}

	/**
	 * Right-clicks an entity. The signature of MultiPlayerGameMode#interact has changed between
	 * versions (with and without an EntityHitResult), so it is looked up once at runtime.
	 */
	private void interactEntity(Minecraft mc, LocalPlayer player, Entity target) {
		if (!interactLookedUp) {
			interactLookedUp = true;
			for (Method m : mc.gameMode.getClass().getMethods()) {
				if (!m.getName().equals("interact")) {
					continue;
				}
				int n = m.getParameterCount();
				if (n == 3 || n == 4) {
					interactMethod = m;
					if (n == 4) {
						break; // prefer the variant with the hit result
					}
				}
			}
		}
		if (interactMethod == null) {
			return;
		}
		try {
			if (interactMethod.getParameterCount() == 3) {
				interactMethod.invoke(mc.gameMode, player, target, InteractionHand.MAIN_HAND);
			} else {
				EntityHitResult hit = new EntityHitResult(target, target.getBoundingBox().getCenter());
				interactMethod.invoke(mc.gameMode, player, target, hit, InteractionHand.MAIN_HAND);
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			interactMethod = null;
		}
	}

	// -------------------------------------------------------------- helpers

	private static Entity nearestGolem(Minecraft mc, AABB box, Vec3 from) {
		List<Entity> list = mc.level.getEntities((Entity) null, box,
				e -> e.isAlive() && EntityType.getKey(e.getType()).getPath().equals("snow_golem"));
		Entity best = null;
		double bestDist = Double.MAX_VALUE;
		for (Entity e : list) {
			double d = e.getBoundingBox().distanceToSqr(from);
			if (d < bestDist) {
				bestDist = d;
				best = e;
			}
		}
		return best;
	}

	private static void clickTopFace(Minecraft mc, LocalPlayer player, BlockPos pos) {
		Vec3 hitPos = new Vec3(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
		mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hitPos, Direction.UP, pos, false));
		player.swing(InteractionHand.MAIN_HAND);
	}

	private static void faceEntity(LocalPlayer player, Entity target) {
		Vec3 to = target.getBoundingBox().getCenter().subtract(player.getEyePosition());
		double flat = Math.sqrt(to.x * to.x + to.z * to.z);
		float yaw = (float) (Mth.atan2(to.z, to.x) * (180.0 / Math.PI)) - 90.0F;
		float pitch = (float) -(Mth.atan2(to.y, flat) * (180.0 / Math.PI));
		player.setYRot(yaw);
		player.setXRot(Mth.clamp(pitch, -90.0F, 90.0F));
		player.yRotO = yaw;
		player.xRotO = player.getXRot();
	}

	private static int countItems(LocalPlayer player, Predicate<ItemStack> matcher) {
		Inventory inv = player.getInventory();
		int total = 0;
		for (int i = 0; i < 36; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && matcher.test(s)) {
				total += s.getCount();
			}
		}
		return total;
	}

	/** Puts a matching item into the selected hand: switches hotbar slot, or swaps it in from the inventory. */
	private static boolean select(Minecraft mc, LocalPlayer player, Predicate<ItemStack> matcher) {
		Inventory inv = player.getInventory();
		for (int i = 0; i < 9; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && matcher.test(s)) {
				inv.setSelectedSlot(i);
				return true;
			}
		}
		for (int i = 9; i < 36; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && matcher.test(s)) {
				mc.gameMode.handleContainerInput(player.inventoryMenu.containerId, i, inv.getSelectedSlot(),
						ContainerInput.SWAP, player);
				return true;
			}
		}
		return false;
	}

	private void waitOrFail(LocalPlayer player) {
		if (++timer > TIMEOUT_TICKS) {
			fail(player, "snow_golem_auto.place_failed");
		}
	}

	private void fail(LocalPlayer player, String key, Object... args) {
		message(player, Component.translatable(key, args));
		reset();
	}

	private void reset() {
		phase = Phase.IDLE;
		ground = null;
		base = null;
		golem = null;
		timer = 0;
		cooldown = 0;
	}

	private static void message(LocalPlayer player, Component text) {
		player.sendOverlayMessage(text);
	}
}
