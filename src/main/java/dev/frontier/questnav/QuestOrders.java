package dev.frontier.questnav;

import java.util.Map;
import static java.util.Map.entry;

/** Quest IDs only. Never infer the destination from translated prose, item stacks or chapter order. */
final class QuestOrders {
    private QuestOrders() {}

    static final Map<Long, String> LINKS = Map.ofEntries(

        // The studies themselves, ticked by StudyAwards.
        entry(0x5125B76A533CDF9CL, "M0"),
        entry(0x0A1B7A9FD3BE6E85L, "M1"),
        entry(0x06272A715A9B3EFDL, "D01"),
        entry(0x4421EC2089B93CB4L, "D02"),
        entry(0x7671E25F2022980DL, "D03"),
        entry(0x6590915D55B6933DL, "D04"),
        entry(0x7B3A49303C8788ECL, "D05"),
        entry(0x0B1B559A7A38FD12L, "D06"),
        entry(0x5D2C174BDF152881L, "D07"),
        entry(0x5462BDAD4B1EEFB8L, "D08"),
        entry(0x40CCF412680B1EC7L, "D09"),
        entry(0x279FEC8E228FF69EL, "D10"),
        entry(0x49953F8522E0047DL, "D11"),
        entry(0x249BBF7C13980C2BL, "D12"),
        entry(0x5996C42F3E0E7B3EL, "D13"),
        entry(0x08E527313A2FD29AL, "D14"),
        entry(0x306E6261D9506CD4L, "D15"),

        // Additional lessons that refer to a specific prerequisite or optional project.
        entry(0x06DB5EAA5B93BBC3L, "M2"),  // pylon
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
