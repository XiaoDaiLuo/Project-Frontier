package dev.frontier.questnav;

import java.util.Map;
import static java.util.Map.entry;

/** Quest IDs only. Never infer the destination from translated prose, item stacks or chapter order. */
final class QuestOrders {
    private QuestOrders() {}

    static final Map<Long, String> LINKS = Map.ofEntries(
        entry(0x3B6558B28CB34D4BL, "M0"),  // wire
        entry(0x2D399FD818D2487FL, "D01"), // first_lot
        entry(0x0D64F8CE92124E27L, "D02"), // rotor
        entry(0x0228E655DF1AA659L, "D03"), // loom
        entry(0x3B8450F88EB82475L, "D04"), // turbo
        entry(0x40B26306F7852D7EL, "D05"), // retort
        entry(0x5C2398C50131E45CL, "D06"), // refinery
        entry(0x3CB957565C0E510DL, "D07"), // polymer
        entry(0x4B062628625D28C7L, "D08"), // weaver
        entry(0x764170056521EC40L, "D09"), // superconductor
        entry(0x1C179F55C5CCB8A2L, "D10"), // dispatch
        entry(0x2F7C599956245C11L, "D11"), // stars
        entry(0x0FCBDBAD27EAD829L, "D12"), // matrix
        entry(0x07F18B2C9F87A248L, "D13"), // bus
        entry(0x6B943257466F5EBAL, "D14"), // fusion_seed
        entry(0x442E8F1CEB48D238L, "D15"), // nuclear

        // Additional lessons that refer to a specific prerequisite or optional project.
        entry(0x06DB5EAA5B93BBC3L, "M2"),  // pylon
        entry(0x0DFA64B65CA57784L, "D01"), // kiln
        entry(0x526A813C844225EBL, "M1"),  // steel_plate
        entry(0x688F9053BC8B61E2L, "D03"), // loom_ready
        entry(0x1F185966FDF070BDL, "D04"), // control
        entry(0x135933E33A0814FBL, "M4"),  // routing
        entry(0x088C09B49BD30313L, "M5"),  // rail_cart
        entry(0x195F64E3D139A3F6L, "D11"), // freight_lot
        entry(0x4CE80BF319AE45E9L, "D12"), // beam
        entry(0x24830D079131074FL, "D15")  // dock
    );
}
