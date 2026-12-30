package dev.frontier.vault;

import java.util.*;
import java.util.function.Predicate;

/** Fixed material IDs and stage values. No dynamic tags or data-pack initiated permissions. */
final class VaultRules {
    static final int BUILD=0, RAW=1, PART=2, BURST=192;
    static final String[] GROUPS={"施工","原料","零件"};
    static final int VIEW=1, STORE=2, TAKE=4, CONSTRUCT=8, STUDY=16, QUEST=32, AUTO=64, ALL=127;
    static final String[] RIGHTS={"查看","存入","取包","施工","交科研","查旧单","自动化"};
    // A purpose-limited grant must not disclose the rest of the public shelf.
    static final Set<String> OLD_ITEMS=Set.of("frontier:foundation","frontier:girder","frontier:safety_rail",
        "frontier:express_belt","frontier:sorter","frontier:merger");
    static final Set<String> DELIVERY_ITEMS=Set.of("frontier:alu_sheet","frontier:bauxite","frontier:bitumen",
        "frontier:chip","frontier:coolant","frontier:copper_coil","frontier:crude_oil","frontier:fiber",
        "frontier:graphite","frontier:iron_plate","frontier:load_frame","frontier:piston_ring","frontier:power_bay",
        "frontier:steel_plate","frontier:sulfur","frontier:superconductor","frontier:wire","frontier:wound_bus",
        "minecraft:coal","minecraft:quartz","minecraft:raw_copper","minecraft:raw_gold","minecraft:raw_iron","minecraft:redstone");
    static boolean applicable(int mask,String id){
        if(!IDS.containsKey(id))return false;
        return (mask&(VIEW|TAKE))!=0
            ||(mask&CONSTRUCT)!=0&&(IDS.get(id)==BUILD||id.equals("frontier:wire"))
            ||(mask&STUDY)!=0&&DELIVERY_ITEMS.contains(id)
            ||(mask&QUEST)!=0&&OLD_ITEMS.contains(id);
    }
    record Size(int types,int total,int each) {
        int space(int used,int kinds,int count,int group,int groupLimit,int cap){
            if(used<0||kinds<0||count<0||group<0||kinds>types||count==0&&kinds>=types)return 0;
            return Math.max(0,Math.min(Math.min(total-used,Math.min(cap,each)-count),Math.min(total,groupLimit)-group));
        }
    }
    record Stage(String name,Size mine,Size team,int ports,int batch,int pay) {
        Size size(int source){return source==1?mine:team;}
    }
    private static final Size NONE=new Size(0,0,0);
    static final Stage[] TIERS={
        new Stage("V0",NONE,NONE,0,0,0),
        new Stage("V1",new Size(8,512,256),NONE,0,0,0),
        new Stage("V2",new Size(8,512,256),new Size(12,1024,256),0,0,0),
        new Stage("V3",new Size(12,1024,512),new Size(16,2048,512),2,1,0),
        new Stage("V3A",new Size(12,1024,512),new Size(16,2048,512),2,1,4),
        new Stage("V4",new Size(12,1024,512),new Size(24,4096,1024),4,2,8),
        new Stage("V5",new Size(16,2048,1024),new Size(32,8192,2048),4,4,16)
    };
    static Stage stage(Predicate<String> has){
        if(!has.test("D01"))return TIERS[0];
        if(!has.test("M1"))return TIERS[1];
        if(!has.test("D03"))return TIERS[2];
        if(!has.test("A1"))return TIERS[3];
        if(!has.test("D07"))return TIERS[4];
        return TIERS[has.test("D09")?6:5];
    }
    static int right(String use){
        if(use==null)return 0;
        return switch(use){case "research"->STUDY;case "build"->CONSTRUCT;case "quest"->QUEST;default->0;};
    }
    static int intake(int offer,int space,int batch,int energy,int target,int amount,int remaining){
        return Math.max(0,Math.min(Math.min(offer,space),Math.min(Math.min(batch,energy/20),Math.min(target-amount,remaining))));
    }
    static final Map<String,Integer> IDS;
    static {
        Map<String,Integer> m=new LinkedHashMap<>();
        group(m,BUILD,"frontier","foundation steel_deck girder safety_rail ramp gantry grating panel panel_window factory_lamp stripe_tile lift_pad service_gate guarded_ramp brace "+
            "belt fast_belt express_belt pipe splitter merger sorter meter manifold drill turbo_drill roller kiln loom retort refinery weaver collider uplink quench fuel_turbine fusion_core pump tank depot "+
            "line_tap utility_pole pylon haul_beam");
        group(m,BUILD,"minecraft","cobblestone stone smooth_stone stone_bricks glass andesite polished_andesite bricks deepslate_bricks polished_deepslate iron_block copper_block "+
            "white_concrete gray_concrete light_gray_concrete black_concrete orange_concrete red_concrete yellow_concrete cyan_concrete blue_concrete green_concrete "+
            "oak_planks spruce_planks birch_planks jungle_planks acacia_planks dark_oak_planks cherry_planks mangrove_planks bamboo_planks crimson_planks warped_planks "+
            "rail powered_rail hopper terracotta");
        group(m,RAW,"minecraft","raw_iron raw_copper coal redstone raw_gold lapis_lazuli quartz diamond charcoal iron_ingot copper_ingot gold_ingot brick sand gravel slime_ball glowstone_dust");
        group(m,RAW,"frontier","sulfur bauxite crude_oil prism_shard");
        group(m,PART,"frontier","slag rivet copper_coil iron_plate wire frame graphite steel_ingot steel_plate rotor ceramic silicon servo control_board logistics_core valve polymer coolant alumina "+
            "aluminum_ingot alu_sheet bitumen fuel_cell salt fiber laminate composite piston_ring turbine sensor optics chip superconductor heat_shield prism_matrix quantum_bus field_lens fusion_cell "+
            "life_support avionics habitat drive observatory stator coupler motor scrap fertilizer drive_module efficiency_module load_frame wound_bus power_bay");

        // Minecraft 1.21.1. Append after the original entries so their order and categories stay stable.
        // Exclude equipment, maps, potions, portable inventories, hives and creative-only items even if stackable.
        // Logs and stems are raw ingredients. Planks keep their original construction category.
        group(m,RAW,"minecraft","oak_log spruce_log birch_log jungle_log acacia_log dark_oak_log cherry_log mangrove_log oak_wood spruce_wood "+
            "birch_wood jungle_wood acacia_wood dark_oak_wood cherry_wood mangrove_wood");
        group(m,RAW,"minecraft","stripped_oak_log stripped_spruce_log stripped_birch_log stripped_jungle_log stripped_acacia_log "+
            "stripped_dark_oak_log stripped_cherry_log stripped_mangrove_log stripped_oak_wood stripped_spruce_wood "+
            "stripped_birch_wood stripped_jungle_wood stripped_acacia_wood stripped_dark_oak_wood stripped_cherry_wood "+
            "stripped_mangrove_wood");
        group(m,RAW,"minecraft","crimson_stem warped_stem crimson_hyphae warped_hyphae stripped_crimson_stem stripped_warped_stem "+
            "stripped_crimson_hyphae stripped_warped_hyphae bamboo bamboo_block stripped_bamboo_block stick mangrove_roots "+
            "muddy_mangrove_roots");
        group(m,RAW,"minecraft","oak_sapling spruce_sapling birch_sapling jungle_sapling acacia_sapling cherry_sapling dark_oak_sapling "+
            "mangrove_propagule oak_leaves spruce_leaves birch_leaves jungle_leaves acacia_leaves cherry_leaves dark_oak_leaves "+
            "mangrove_leaves azalea_leaves flowering_azalea_leaves azalea flowering_azalea");

        // Ores, mineral resources and loose terrain.
        group(m,RAW,"minecraft","coal_ore deepslate_coal_ore iron_ore deepslate_iron_ore copper_ore deepslate_copper_ore gold_ore "+
            "deepslate_gold_ore redstone_ore deepslate_redstone_ore emerald_ore deepslate_emerald_ore lapis_ore "+
            "deepslate_lapis_ore diamond_ore deepslate_diamond_ore nether_gold_ore nether_quartz_ore ancient_debris "+
            "raw_iron_block raw_copper_block raw_gold_block");
        group(m,RAW,"minecraft","coal_block gold_block diamond_block netherite_block lapis_block emerald_block amethyst_block emerald "+
            "amethyst_shard netherite_ingot netherite_scrap iron_nugget gold_nugget echo_shard flint clay_ball clay "+
            "nether_brick prismarine_shard prismarine_crystals");
        group(m,RAW,"minecraft","dirt grass_block coarse_dirt podzol rooted_dirt mud mycelium red_sand snow snow_block ice packed_ice blue_ice "+
            "sponge wet_sponge crimson_nylium warped_nylium netherrack soul_sand soul_soil magma_block dripstone_block "+
            "pointed_dripstone small_amethyst_bud medium_amethyst_bud large_amethyst_bud amethyst_cluster");

        // Plants, crops, ingredients, ordinary food and drops.
        group(m,RAW,"minecraft","wheat_seeds pumpkin_seeds melon_seeds beetroot_seeds torchflower_seeds pitcher_pod cocoa_beans wheat carrot potato "+
            "beetroot pumpkin melon melon_slice hay_block sugar_cane sugar cactus kelp dried_kelp dried_kelp_block nether_wart "+
            "sweet_berries glow_berries apple chorus_flower chorus_fruit popped_chorus_fruit");
        group(m,RAW,"minecraft","bread cookie pumpkin_pie baked_potato poisonous_potato golden_carrot golden_apple enchanted_golden_apple beef "+
            "cooked_beef porkchop cooked_porkchop chicken cooked_chicken mutton cooked_mutton rabbit cooked_rabbit cod "+
            "cooked_cod salmon cooked_salmon tropical_fish pufferfish");
        group(m,RAW,"minecraft","brown_mushroom red_mushroom brown_mushroom_block red_mushroom_block mushroom_stem crimson_fungus warped_fungus "+
            "crimson_roots warped_roots nether_sprouts weeping_vines twisting_vines nether_wart_block warped_wart_block vine "+
            "glow_lichen lily_pad moss_carpet moss_block hanging_roots big_dripleaf small_dripleaf short_grass tall_grass fern "+
            "large_fern dead_bush seagrass sea_pickle");
        group(m,RAW,"minecraft","dandelion poppy blue_orchid allium azure_bluet red_tulip orange_tulip white_tulip pink_tulip oxeye_daisy "+
            "cornflower lily_of_the_valley wither_rose torchflower pitcher_plant spore_blossom pink_petals sunflower lilac "+
            "rose_bush peony");
        group(m,RAW,"minecraft","leather rabbit_hide rabbit_foot feather honeycomb turtle_scute armadillo_scute turtle_egg sniffer_egg ink_sac "+
            "glow_ink_sac string cobweb bone bone_meal bone_block rotten_flesh spider_eye gunpowder blaze_rod breeze_rod "+
            "ghast_tear magma_cream phantom_membrane shulker_shell nautilus_shell heart_of_the_sea nether_star dragon_breath");
        group(m,RAW,"minecraft","skeleton_skull wither_skeleton_skull zombie_head creeper_head dragon_head piglin_head");
        group(m,RAW,"minecraft","white_dye orange_dye magenta_dye light_blue_dye yellow_dye lime_dye pink_dye gray_dye light_gray_dye cyan_dye "+
            "purple_dye blue_dye brown_dye green_dye red_dye black_dye");

        // Wood products, masonry and metalwork.
        group(m,BUILD,"minecraft","bamboo_mosaic bamboo_mosaic_slab bamboo_mosaic_stairs");
        group(m,BUILD,"minecraft","oak_slab oak_stairs oak_fence oak_fence_gate oak_door oak_trapdoor");
        group(m,BUILD,"minecraft","spruce_slab spruce_stairs spruce_fence spruce_fence_gate spruce_door spruce_trapdoor");
        group(m,BUILD,"minecraft","birch_slab birch_stairs birch_fence birch_fence_gate birch_door birch_trapdoor");
        group(m,BUILD,"minecraft","jungle_slab jungle_stairs jungle_fence jungle_fence_gate jungle_door jungle_trapdoor");
        group(m,BUILD,"minecraft","acacia_slab acacia_stairs acacia_fence acacia_fence_gate acacia_door acacia_trapdoor");
        group(m,BUILD,"minecraft","dark_oak_slab dark_oak_stairs dark_oak_fence dark_oak_fence_gate dark_oak_door dark_oak_trapdoor");
        group(m,BUILD,"minecraft","cherry_slab cherry_stairs cherry_fence cherry_fence_gate cherry_door cherry_trapdoor");
        group(m,BUILD,"minecraft","mangrove_slab mangrove_stairs mangrove_fence mangrove_fence_gate mangrove_door mangrove_trapdoor");
        group(m,BUILD,"minecraft","bamboo_slab bamboo_stairs bamboo_fence bamboo_fence_gate bamboo_door bamboo_trapdoor");
        group(m,BUILD,"minecraft","crimson_slab crimson_stairs crimson_fence crimson_fence_gate crimson_door crimson_trapdoor");
        group(m,BUILD,"minecraft","warped_slab warped_stairs warped_fence warped_fence_gate warped_door warped_trapdoor");
        group(m,BUILD,"minecraft","iron_bars iron_door iron_trapdoor chain ladder scaffolding");
        group(m,BUILD,"minecraft","stone_slab smooth_stone_slab cobblestone_slab stone_brick_slab mossy_cobblestone cobblestone_stairs "+
            "mossy_stone_bricks cracked_stone_bricks chiseled_stone_bricks stone_brick_stairs cobblestone_wall "+
            "mossy_cobblestone_wall mossy_stone_brick_wall stone_brick_wall mossy_stone_brick_stairs mossy_cobblestone_stairs "+
            "stone_stairs mossy_stone_brick_slab mossy_cobblestone_slab");
        group(m,BUILD,"minecraft","granite polished_granite diorite polished_diorite calcite granite_wall andesite_wall diorite_wall "+
            "polished_granite_stairs polished_diorite_stairs granite_stairs andesite_stairs polished_andesite_stairs "+
            "diorite_stairs polished_granite_slab polished_diorite_slab granite_slab andesite_slab polished_andesite_slab "+
            "diorite_slab");
        group(m,BUILD,"minecraft","deepslate cobbled_deepslate tuff tuff_slab tuff_stairs tuff_wall chiseled_tuff polished_tuff polished_tuff_slab "+
            "polished_tuff_stairs polished_tuff_wall tuff_bricks tuff_brick_slab tuff_brick_stairs tuff_brick_wall "+
            "chiseled_tuff_bricks cracked_deepslate_bricks deepslate_tiles cracked_deepslate_tiles chiseled_deepslate "+
            "cobbled_deepslate_wall polished_deepslate_wall deepslate_brick_wall deepslate_tile_wall cobbled_deepslate_stairs "+
            "polished_deepslate_stairs deepslate_brick_stairs deepslate_tile_stairs cobbled_deepslate_slab "+
            "polished_deepslate_slab deepslate_brick_slab deepslate_tile_slab");
        group(m,BUILD,"minecraft","sandstone chiseled_sandstone cut_sandstone sandstone_slab cut_sandstone_slab red_sandstone_slab "+
            "cut_red_sandstone_slab smooth_red_sandstone smooth_sandstone sandstone_stairs red_sandstone_wall sandstone_wall "+
            "red_sandstone chiseled_red_sandstone cut_red_sandstone red_sandstone_stairs smooth_red_sandstone_stairs "+
            "smooth_sandstone_stairs smooth_red_sandstone_slab smooth_sandstone_slab");
        group(m,BUILD,"minecraft","brick_slab mud_brick_slab packed_mud mud_bricks brick_stairs mud_brick_stairs brick_wall mud_brick_wall");
        group(m,BUILD,"minecraft","obsidian basalt polished_basalt smooth_basalt blackstone_wall polished_blackstone_wall "+
            "polished_blackstone_brick_wall crying_obsidian blackstone blackstone_slab blackstone_stairs gilded_blackstone "+
            "polished_blackstone polished_blackstone_slab polished_blackstone_stairs chiseled_polished_blackstone "+
            "polished_blackstone_bricks polished_blackstone_brick_slab polished_blackstone_brick_stairs "+
            "cracked_polished_blackstone_bricks");
        group(m,BUILD,"minecraft","nether_brick_slab nether_bricks cracked_nether_bricks chiseled_nether_bricks nether_brick_fence "+
            "nether_brick_stairs nether_brick_wall red_nether_brick_wall red_nether_bricks red_nether_brick_stairs "+
            "red_nether_brick_slab");
        group(m,BUILD,"minecraft","quartz_slab prismarine_slab prismarine_brick_slab dark_prismarine_slab smooth_quartz prismarine_wall "+
            "chiseled_quartz_block quartz_block quartz_bricks quartz_pillar quartz_stairs prismarine prismarine_bricks "+
            "dark_prismarine prismarine_stairs prismarine_brick_stairs dark_prismarine_stairs smooth_quartz_stairs "+
            "smooth_quartz_slab");
        group(m,BUILD,"minecraft","purpur_slab purpur_block purpur_pillar purpur_stairs end_stone end_stone_bricks end_stone_brick_wall "+
            "end_stone_brick_stairs end_stone_brick_slab");
        group(m,BUILD,"minecraft","exposed_copper weathered_copper oxidized_copper waxed_copper_block waxed_exposed_copper waxed_weathered_copper "+
            "waxed_oxidized_copper");
        group(m,BUILD,"minecraft","chiseled_copper exposed_chiseled_copper weathered_chiseled_copper oxidized_chiseled_copper waxed_chiseled_copper "+
            "waxed_exposed_chiseled_copper waxed_weathered_chiseled_copper waxed_oxidized_chiseled_copper");
        group(m,BUILD,"minecraft","cut_copper exposed_cut_copper weathered_cut_copper oxidized_cut_copper waxed_cut_copper waxed_exposed_cut_copper "+
            "waxed_weathered_cut_copper waxed_oxidized_cut_copper");
        group(m,BUILD,"minecraft","cut_copper_stairs exposed_cut_copper_stairs weathered_cut_copper_stairs oxidized_cut_copper_stairs "+
            "waxed_cut_copper_stairs waxed_exposed_cut_copper_stairs waxed_weathered_cut_copper_stairs "+
            "waxed_oxidized_cut_copper_stairs");
        group(m,BUILD,"minecraft","cut_copper_slab exposed_cut_copper_slab weathered_cut_copper_slab oxidized_cut_copper_slab waxed_cut_copper_slab "+
            "waxed_exposed_cut_copper_slab waxed_weathered_cut_copper_slab waxed_oxidized_cut_copper_slab");
        group(m,BUILD,"minecraft","copper_grate exposed_copper_grate weathered_copper_grate oxidized_copper_grate waxed_copper_grate "+
            "waxed_exposed_copper_grate waxed_weathered_copper_grate waxed_oxidized_copper_grate");
        group(m,BUILD,"minecraft","copper_door exposed_copper_door weathered_copper_door oxidized_copper_door waxed_copper_door "+
            "waxed_exposed_copper_door waxed_weathered_copper_door waxed_oxidized_copper_door");
        group(m,BUILD,"minecraft","copper_trapdoor exposed_copper_trapdoor weathered_copper_trapdoor oxidized_copper_trapdoor waxed_copper_trapdoor "+
            "waxed_exposed_copper_trapdoor waxed_weathered_copper_trapdoor waxed_oxidized_copper_trapdoor");

        // Glass, coloured blocks and lighting.
        group(m,BUILD,"minecraft","tinted_glass glass_pane candle");
        group(m,BUILD,"minecraft","white_wool orange_wool magenta_wool light_blue_wool yellow_wool lime_wool pink_wool gray_wool light_gray_wool "+
            "cyan_wool purple_wool blue_wool brown_wool green_wool red_wool black_wool");
        group(m,BUILD,"minecraft","white_carpet orange_carpet magenta_carpet light_blue_carpet yellow_carpet lime_carpet pink_carpet gray_carpet "+
            "light_gray_carpet cyan_carpet purple_carpet blue_carpet brown_carpet green_carpet red_carpet black_carpet");
        group(m,BUILD,"minecraft","white_terracotta orange_terracotta magenta_terracotta light_blue_terracotta yellow_terracotta lime_terracotta "+
            "pink_terracotta gray_terracotta light_gray_terracotta cyan_terracotta purple_terracotta blue_terracotta "+
            "brown_terracotta green_terracotta red_terracotta black_terracotta");
        group(m,BUILD,"minecraft","white_glazed_terracotta orange_glazed_terracotta magenta_glazed_terracotta light_blue_glazed_terracotta "+
            "yellow_glazed_terracotta lime_glazed_terracotta pink_glazed_terracotta gray_glazed_terracotta "+
            "light_gray_glazed_terracotta cyan_glazed_terracotta purple_glazed_terracotta blue_glazed_terracotta "+
            "brown_glazed_terracotta green_glazed_terracotta red_glazed_terracotta black_glazed_terracotta");
        group(m,BUILD,"minecraft","magenta_concrete light_blue_concrete lime_concrete pink_concrete purple_concrete brown_concrete");
        group(m,BUILD,"minecraft","white_concrete_powder orange_concrete_powder magenta_concrete_powder light_blue_concrete_powder "+
            "yellow_concrete_powder lime_concrete_powder pink_concrete_powder gray_concrete_powder light_gray_concrete_powder "+
            "cyan_concrete_powder purple_concrete_powder blue_concrete_powder brown_concrete_powder green_concrete_powder "+
            "red_concrete_powder black_concrete_powder");
        group(m,BUILD,"minecraft","white_stained_glass orange_stained_glass magenta_stained_glass light_blue_stained_glass yellow_stained_glass "+
            "lime_stained_glass pink_stained_glass gray_stained_glass light_gray_stained_glass cyan_stained_glass "+
            "purple_stained_glass blue_stained_glass brown_stained_glass green_stained_glass red_stained_glass "+
            "black_stained_glass");
        group(m,BUILD,"minecraft","white_stained_glass_pane orange_stained_glass_pane magenta_stained_glass_pane light_blue_stained_glass_pane "+
            "yellow_stained_glass_pane lime_stained_glass_pane pink_stained_glass_pane gray_stained_glass_pane "+
            "light_gray_stained_glass_pane cyan_stained_glass_pane purple_stained_glass_pane blue_stained_glass_pane "+
            "brown_stained_glass_pane green_stained_glass_pane red_stained_glass_pane black_stained_glass_pane");
        group(m,BUILD,"minecraft","white_candle orange_candle magenta_candle light_blue_candle yellow_candle lime_candle pink_candle gray_candle "+
            "light_gray_candle cyan_candle purple_candle blue_candle brown_candle green_candle red_candle black_candle");
        group(m,BUILD,"minecraft","torch soul_torch lantern soul_lantern glowstone sea_lantern end_rod shroomlight ochre_froglight verdant_froglight "+
            "pearlescent_froglight carved_pumpkin jack_o_lantern");
        group(m,BUILD,"minecraft","dead_tube_coral_block dead_brain_coral_block dead_bubble_coral_block dead_fire_coral_block dead_horn_coral_block "+
            "tube_coral_block brain_coral_block bubble_coral_block fire_coral_block horn_coral_block tube_coral brain_coral "+
            "bubble_coral fire_coral horn_coral dead_brain_coral dead_bubble_coral dead_fire_coral dead_horn_coral "+
            "dead_tube_coral tube_coral_fan brain_coral_fan bubble_coral_fan fire_coral_fan horn_coral_fan dead_tube_coral_fan "+
            "dead_brain_coral_fan dead_bubble_coral_fan dead_fire_coral_fan dead_horn_coral_fan");
        group(m,BUILD,"minecraft","bookshelf flower_pot item_frame glow_item_frame honeycomb_block");

        // Redstone components and utility blocks. Only unchanged, empty default stacks pass Vault.accepts.
        group(m,PART,"minecraft","redstone_torch redstone_block repeater comparator piston sticky_piston slime_block honey_block observer dispenser "+
            "dropper target lever lightning_rod daylight_detector sculk_sensor calibrated_sculk_sensor tripwire_hook "+
            "trapped_chest tnt redstone_lamp note_block detector_rail activator_rail crafter");
        group(m,PART,"minecraft","stone_button polished_blackstone_button oak_button spruce_button birch_button jungle_button acacia_button "+
            "cherry_button dark_oak_button mangrove_button bamboo_button crimson_button warped_button");
        group(m,PART,"minecraft","stone_pressure_plate polished_blackstone_pressure_plate light_weighted_pressure_plate "+
            "heavy_weighted_pressure_plate oak_pressure_plate spruce_pressure_plate birch_pressure_plate jungle_pressure_plate "+
            "acacia_pressure_plate cherry_pressure_plate dark_oak_pressure_plate mangrove_pressure_plate bamboo_pressure_plate "+
            "crimson_pressure_plate warped_pressure_plate");
        group(m,PART,"minecraft","copper_bulb exposed_copper_bulb weathered_copper_bulb oxidized_copper_bulb waxed_copper_bulb "+
            "waxed_exposed_copper_bulb waxed_weathered_copper_bulb waxed_oxidized_copper_bulb");
        group(m,PART,"minecraft","crafting_table furnace smoker blast_furnace chest barrel ender_chest chiseled_bookshelf enchanting_table "+
            "brewing_stand cauldron anvil chipped_anvil damaged_anvil grindstone smithing_table stonecutter loom "+
            "cartography_table fletching_table composter lectern jukebox bell beacon conduit campfire soul_campfire lodestone "+
            "respawn_anchor");
        group(m,PART,"minecraft","sculk sculk_vein sculk_catalyst sculk_shrieker");

        // Crafting components, smithing templates and pottery sherds.
        group(m,PART,"minecraft","paper book bowl glass_bottle blaze_powder fermented_spider_eye glistering_melon_slice ender_eye heavy_core "+
            "disc_fragment_5");
        group(m,PART,"minecraft","netherite_upgrade_smithing_template sentry_armor_trim_smithing_template dune_armor_trim_smithing_template "+
            "coast_armor_trim_smithing_template wild_armor_trim_smithing_template ward_armor_trim_smithing_template "+
            "eye_armor_trim_smithing_template vex_armor_trim_smithing_template tide_armor_trim_smithing_template "+
            "snout_armor_trim_smithing_template rib_armor_trim_smithing_template spire_armor_trim_smithing_template "+
            "wayfinder_armor_trim_smithing_template shaper_armor_trim_smithing_template silence_armor_trim_smithing_template "+
            "raiser_armor_trim_smithing_template host_armor_trim_smithing_template flow_armor_trim_smithing_template "+
            "bolt_armor_trim_smithing_template");
        group(m,PART,"minecraft","angler_pottery_sherd archer_pottery_sherd arms_up_pottery_sherd blade_pottery_sherd brewer_pottery_sherd "+
            "burn_pottery_sherd danger_pottery_sherd explorer_pottery_sherd flow_pottery_sherd friend_pottery_sherd "+
            "guster_pottery_sherd heart_pottery_sherd heartbreak_pottery_sherd howl_pottery_sherd miner_pottery_sherd "+
            "mourner_pottery_sherd plenty_pottery_sherd prize_pottery_sherd scrape_pottery_sherd sheaf_pottery_sherd "+
            "shelter_pottery_sherd skull_pottery_sherd snort_pottery_sherd");
        IDS=Collections.unmodifiableMap(m);
    }
    private static void group(Map<String,Integer> map,int category,String namespace,String names){
        for(String name:names.split(" "))if(map.put(namespace+":"+name,category)!=null)throw new IllegalArgumentException(name);
    }
    private VaultRules(){}
}
