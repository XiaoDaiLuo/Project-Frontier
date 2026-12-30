package dev.frontier.gear;

import com.mojang.serialization.Codec;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.NeoForgeMod;
import net.neoforged.neoforge.event.entity.living.LivingEquipmentChangeEvent;
import net.neoforged.neoforge.event.level.BlockDropsEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Field equipment uses vanilla slots and sync. No client-supplied flight or inventory packets. */
public final class Gear {
    private static final String MOD = "frontier";
    private static final ResourceLocation CELL = id("fuel_cell");
    private static final int CELL_SECONDS = 120;
    private static final int CAPACITY = CELL_SECONDS * 3;
    private static final String PARTIAL_TICKS = "frontier:flight_ticks";
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD);
    private static final DeferredRegister<ArmorMaterial> MATERIALS =
            DeferredRegister.create(Registries.ARMOR_MATERIAL, MOD);
    private static final DeferredRegister.DataComponents COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, MOD);
    private static final Holder<ArmorMaterial> FIELD = MATERIALS.register("field", () ->
            new ArmorMaterial(Map.of(ArmorItem.Type.HELMET, 2, ArmorItem.Type.BOOTS, 2, ArmorItem.Type.CHESTPLATE, 4),
                    9, SoundEvents.ARMOR_EQUIP_IRON, () -> Ingredient.of(Items.IRON_INGOT),
                    List.of(new ArmorMaterial.Layer(id("field"))), 0f, 0f));

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<Integer>> CHARGE =
            COMPONENTS.registerComponentType("flight_seconds",
                    b -> b.persistent(Codec.intRange(0, CAPACITY)).networkSynchronized(ByteBufCodecs.VAR_INT));
    public static final DeferredItem<ArmorItem> BOOTS = ITEMS.register("trail_boots",
            () -> new Suit(ArmorItem.Type.BOOTS, new Item.Properties().durability(520)));
    public static final DeferredItem<ArmorItem> VISOR = ITEMS.register("night_visor",
            () -> new Suit(ArmorItem.Type.HELMET, new Item.Properties().durability(440)));
    public static final DeferredItem<ArmorItem> PACK = ITEMS.register("hover_pack",
            () -> new Suit(ArmorItem.Type.CHESTPLATE, new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> DRIVER = ITEMS.register("impact_driver", ImpactDriver::new);

    private Gear() {}

    public static void init(IEventBus modBus) {
        COMPONENTS.register(modBus);
        MATERIALS.register(modBus);
        ITEMS.register(modBus);
        NeoForge.EVENT_BUS.addListener(Gear::onTick);
        NeoForge.EVENT_BUS.addListener(Gear::onChange);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, Gear::onDrops);
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD, path);
    }

    /** The crafting recipe includes one fuel cell. An explicit zero must stay empty across save/load. */
    public static int seconds(ItemStack stack) {
        return stack.is(PACK.get()) ? stack.getOrDefault(CHARGE.get(), CELL_SECONDS) : 0;
    }

    private static boolean useCell(Player player) {
        if (player.isCreative()) return true;
        for (ItemStack stack : player.getInventory().items) {
            if (!stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).equals(CELL)) {
                stack.shrink(1);
                player.getInventory().setChanged();
                return true;
            }
        }
        return false;
    }

    private static void notice(Player player, String key, Object... values) {
        player.displayClientMessage(Component.translatable("gear.frontier." + key, values), true);
    }

    private static void refreshVisor(ServerPlayer player) {
        MobEffectInstance effect = player.getEffect(MobEffects.NIGHT_VISION);
        // Avoid the final ten seconds of night vision, when the vanilla renderer flashes.
        if (effect == null || (!effect.isInfiniteDuration() && effect.getDuration() < 265
                && effect.getAmplifier() == 0)) {
            player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 340, 0, true, false, false));
        }
    }

    private static void onTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !player.isAlive() || player.isSpectator()) return;
        if ((player.tickCount % 40) == 0 && player.getItemBySlot(EquipmentSlot.HEAD).is(VISOR.get())) {
            refreshVisor(player);
        }
        if (!player.getAbilities().flying || player.isCreative()) return;
        ItemStack pack = player.getItemBySlot(EquipmentSlot.CHEST);
        int charge = seconds(pack);
        if (charge <= 0) return;

        // Only dirty/sync the item once per second. Keep sub-second use across takeoffs and pack swaps.
        var data = player.getPersistentData();
        int ticks = data.getInt(PARTIAL_TICKS) + 1;
        if (ticks < 20) {
            data.putInt(PARTIAL_TICKS, ticks);
            return;
        }
        data.remove(PARTIAL_TICKS);
        int left = charge - 1;
        if (left == 0 && useCell(player)) {
            left = CELL_SECONDS;
            notice(player, "autoload", left);
        } else if (left == 0) {
            notice(player, "empty");
        } else if (left == 15 || left == 5) {
            notice(player, "reserve", left);
        }
        pack.set(CHARGE.get(), left);
    }

    private static void onChange(LivingEquipmentChangeEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !player.isAlive()) return;
        if (event.getSlot() == EquipmentSlot.HEAD) {
            if (event.getTo().is(VISOR.get())) {
                refreshVisor(player);
            } else if (event.getFrom().is(VISOR.get())) {
                MobEffectInstance nv = player.getEffect(MobEffects.NIGHT_VISION);
                if (nv != null && nv.isAmbient() && !nv.isVisible() && !nv.showIcon()
                        && nv.getAmplifier() == 0 && !nv.isInfiniteDuration() && nv.getDuration() <= 340) {
                    player.removeEffect(MobEffects.NIGHT_VISION);
                }
            }
        }
        if (event.getSlot() == EquipmentSlot.CHEST && seconds(event.getFrom()) > 0
                && seconds(event.getTo()) == 0 && !player.onGround() && !player.isCreative() && !player.isSpectator()) {
            // Also applies if the pilot takes the pack off midair.
            player.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 300, 0, true, false, true));
        }
    }

    private static class Suit extends ArmorItem {
        Suit(Type type, Properties properties) {
            super(FIELD, type, properties);
        }

        @Override
        public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
            ItemAttributeModifiers base = super.getDefaultAttributeModifiers(stack);
            if (type == Type.BOOTS) {
                return base
                        .withModifierAdded(Attributes.MOVEMENT_SPEED,
                                new AttributeModifier(id("trail_speed"), 0.15, AttributeModifier.Operation.ADD_MULTIPLIED_BASE),
                                EquipmentSlotGroup.FEET)
                        .withModifierAdded(Attributes.STEP_HEIGHT,
                                new AttributeModifier(id("trail_step"), 0.5, AttributeModifier.Operation.ADD_VALUE),
                                EquipmentSlotGroup.FEET)
                        .withModifierAdded(Attributes.JUMP_STRENGTH,
                                new AttributeModifier(id("trail_jump"), 0.18, AttributeModifier.Operation.ADD_VALUE),
                                EquipmentSlotGroup.FEET)
                        .withModifierAdded(Attributes.SAFE_FALL_DISTANCE,
                                new AttributeModifier(id("trail_cushion"), 9, AttributeModifier.Operation.ADD_VALUE),
                                EquipmentSlotGroup.FEET);
            }
            // NeoForge removes the modifier on unequip. Never toggle creative mode or abilities directly.
            if (type == Type.CHESTPLATE && seconds(stack) > 0) {
                return base.withModifierAdded(NeoForgeMod.CREATIVE_FLIGHT,
                        new AttributeModifier(id("pack_flight"), 1, AttributeModifier.Operation.ADD_VALUE),
                        EquipmentSlotGroup.CHEST);
            }
            return base;
        }

        @Override
        public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            if (type != Type.CHESTPLATE || !player.isShiftKeyDown()) return super.use(level, player, hand);
            ItemStack pack = player.getItemInHand(hand);
            if (!level.isClientSide()) {
                int left = seconds(pack);
                if (left + CELL_SECONDS > CAPACITY) {
                    notice(player, "full");
                } else if (useCell(player)) {
                    pack.set(CHARGE.get(), left + CELL_SECONDS);
                    notice(player, "level", left + CELL_SECONDS, CAPACITY);
                } else {
                    notice(player, "no_cell");
                }
            }
            return InteractionResultHolder.sidedSuccess(pack, level.isClientSide());
        }

        @Override
        public boolean isBarVisible(ItemStack stack) {
            return type == Type.CHESTPLATE || super.isBarVisible(stack);
        }

        @Override
        public int getBarWidth(ItemStack stack) {
            return type == Type.CHESTPLATE ? Math.round(13f * seconds(stack) / CAPACITY) : super.getBarWidth(stack);
        }

        @Override
        public int getBarColor(ItemStack stack) {
            return type == Type.CHESTPLATE ? (seconds(stack) <= 15 ? 0xF88752 : 0x52DFCD) : super.getBarColor(stack);
        }

        @Override
        public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
            if (type == Type.CHESTPLATE) {
                lines.add(Component.translatable("gear.frontier.level", seconds(stack), CAPACITY).withStyle(ChatFormatting.AQUA));
                lines.add(Component.translatable("gear.frontier.controls").withStyle(ChatFormatting.GRAY));
                lines.add(Component.translatable("gear.frontier.fill").withStyle(ChatFormatting.GRAY));
            } else {
                lines.add(Component.translatable(getDescriptionId() + ".hint").withStyle(ChatFormatting.GRAY));
            }
        }
    }

    private static boolean isConstruction(BlockState state) {
        ResourceLocation name = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return switch (name.getNamespace()) {
            case MOD -> !name.getPath().endsWith("_deposit");
            case "framedblocks", "storagedrawers" -> true;
            default -> false;
        };
    }

    private static class ImpactDriver extends Item {
        ImpactDriver() {
            super(new Properties().stacksTo(1));
        }

        @Override
        public float getDestroySpeed(ItemStack stack, BlockState state) {
            return isConstruction(state) ? 64f : 1f;
        }

        @Override
        public boolean isCorrectToolForDrops(ItemStack stack, BlockState state) {
            return isConstruction(state);
        }

        @Override
        public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
            lines.add(Component.translatable(getDescriptionId() + ".hint").withStyle(ChatFormatting.GRAY));
        }
    }

    /** Only process real, permitted harvests. Never destroy blocks or generate extra loot ourselves. */
    private static void onDrops(BlockDropsEvent event) {
        if (!(event.getBreaker() instanceof ServerPlayer player) || player.isCreative()
                || !event.getTool().is(DRIVER.get()) || !isConstruction(event.getState())) return;
        event.getDrops().removeIf(entity -> {
            ItemStack stack = entity.getItem();
            player.getInventory().add(stack);
            return stack.isEmpty();
        });
    }
}
