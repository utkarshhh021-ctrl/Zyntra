package com.zyntra.mesh.hardware

data class FirstAidTopic(
    val id: String,
    val title: String,
    val category: String,
    val urgency: String,
    val steps: List<String>,
    val warning: String
)

/**
 * 100% Offline First-Aid & Disaster Survival Handbook in clean English with zero emojis.
 */
object FirstAidHandbook {

    val topics: List<FirstAidTopic> = listOf(
        FirstAidTopic(
            id = "bleeding",
            title = "Severe Bleeding Control",
            category = "TRAUMA",
            urgency = "CRITICAL",
            steps = listOf(
                "Ensure the area is safe before approaching the injured person.",
                "Apply firm, continuous direct pressure directly over the wound using clean gauze or cloth.",
                "If bleeding soaks through, place another dressing on top; never remove the soaked layer.",
                "For life-threatening limb bleeding that does not stop with pressure, apply a tourniquet 5 to 7 cm above the wound (never over a joint) and tighten until bleeding stops.",
                "Record the exact time the tourniquet was applied and broadcast a Medical Emergency SOS."
            ),
            warning = "Do not loosen an applied tourniquet once severe bleeding has been controlled."
        ),
        FirstAidTopic(
            id = "cpr",
            title = "Adult Hands-Only CPR",
            category = "CARDIAC",
            urgency = "CRITICAL",
            steps = listOf(
                "Check responsiveness by tapping shoulders firmly and shouting. Check for normal breathing for no more than 10 seconds.",
                "Trigger Zyntra SOS Beacon immediately to alert nearby mesh responders.",
                "Place the heel of one hand on the center of the chest, interlock your other hand on top, and lock your elbows.",
                "Push hard and fast at a depth of 5 to 6 cm and a rate of 100 to 120 compressions per minute.",
                "Allow full chest recoil after each compression and minimize interruptions."
            ),
            warning = "Continue uninterrupted compressions until breathing resumes or trained rescue arrives."
        ),
        FirstAidTopic(
            id = "shock",
            title = "Treating Medical Shock",
            category = "TRAUMA",
            urgency = "HIGH",
            steps = listOf(
                "Lay the person flat on their back on an insulated surface if spinal injury is not suspected.",
                "Elevate the legs roughly 30 cm if there is no suspected leg, hip, or spine fracture.",
                "Keep the person warm using jackets or emergency blankets to prevent heat loss.",
                "Loosen tight collars, belts, or gear around the neck and chest.",
                "Monitor breathing and pulse continuously while awaiting extraction."
            ),
            warning = "Do not give food or water to someone who is confused, vomiting, or severely injured."
        ),
        FirstAidTopic(
            id = "trapped",
            title = "Trapped Under Debris Protocol",
            category = "RESCUE",
            urgency = "CRITICAL",
            steps = listOf(
                "Cover your mouth and nose with cloth to filter dust before moving or calling out.",
                "Switch Zyntra to Survival 60s Power Mode to conserve battery while broadcasting your SOS GPS/RSSI beacon.",
                "Tap rhythmically on pipes, concrete, or metal in groups of three instead of shouting continuously.",
                "Avoid lighting matches or lighters due to potential gas leaks in collapsed structures.",
                "Enable Flashlight SOS Morse intermittently if light can reach a surface gap."
            ),
            warning = "Conserve oxygen and phone battery; only trigger the Rescue Siren when responders are nearby."
        ),
        FirstAidTopic(
            id = "fractures",
            title = "Fractures and Immobilization",
            category = "TRAUMA",
            urgency = "MODERATE",
            steps = listOf(
                "Immobilize the injured limb in the position found; never force bones back into alignment.",
                "Pad splints made from rigid boards, rolled magazines, or trekking poles with cloth.",
                "Secure the splint above and below the injury site without restricting circulation.",
                "Check capillary refill, warmth, and sensation in fingers or toes below the splint every 15 minutes."
            ),
            warning = "If the person cannot move fingers/toes or skin turns pale or cold, loosen the wrap slightly."
        ),
        FirstAidTopic(
            id = "burns",
            title = "Thermal Burn Care",
            category = "INJURY",
            urgency = "MODERATE",
            steps = listOf(
                "Cool the burn under cool (never ice-cold) clean water for 10 to 20 minutes.",
                "Gently remove rings, watches, and tight items near the burn before swelling starts.",
                "Cover loosely with sterile non-stick dressing or clean plastic wrap.",
                "Do not burst blisters and do not apply butter, oil, or toothpaste."
            ),
            warning = "Burns affecting the face, airway, hands, or large body areas require immediate evacuation."
        ),
        FirstAidTopic(
            id = "hypothermia",
            title = "Hypothermia and Exposure",
            category = "ENVIRONMENT",
            urgency = "HIGH",
            steps = listOf(
                "Move the person out of wind and rain into shelter and insulate them from cold ground.",
                "Remove wet clothing carefully and replace with dry layers covering the head and torso.",
                "Warm the core gradually using dry blankets and skin-to-skin warmth.",
                "If fully alert and able to swallow, offer warm sweet fluids slowly."
            ),
            warning = "Handle severely hypothermic individuals gently; rough movement can trigger cardiac arrest."
        ),
        FirstAidTopic(
            id = "hydration",
            title = "Emergency Water and Dehydration",
            category = "SURVIVAL",
            urgency = "MODERATE",
            steps = listOf(
                "Prioritize potable water over food; boil questionable water at a rolling boil for at least 1 minute (3 minutes above 2,000 m).",
                "Administer small, frequent sips rather than gulping large quantities at once.",
                "Prepare oral rehydration if possible: 1 liter clean water with 6 level teaspoons sugar and 0.5 level teaspoon salt.",
                "Rest in shade during peak heat hours to minimize fluid loss."
            ),
            warning = "Never drink seawater, floodwater contaminated with sewage, or stagnant chemical runoff."
        )
    )
}
