package com.spacemod.client.sky;

import com.spacemod.orbit.SolarSystem;

/**
 * The colour of each body as a point of light (Dec 10): the orbit map's dots and the sky's far
 * planets and moons use the same ones. 0xAARRGGBB.
 */
public final class BodyColours {
    private BodyColours() {}

    public static int dot(SolarSystem.Body b) {
        String n = b.name;
        return b.parent == null ? 0xFFFFF2C0 : n.equals("Moon") ? 0xFFB8B8B8 : n.equals("Mars") ? 0xFFD0603A : n.equals("Nether") ? 0xFFB02A1E : n.equals("Jupiter") ? 0xFFD8B48A : n.equals("Io") ? 0xFFD8BE45
                        : n.equals("Europa") ? 0xFFE6EAEC : n.equals("Ganymede") ? 0xFF9A948C : n.equals("Callisto") ? 0xFF6A6058
                        : n.equals("Saturn") ? 0xFFE2CC98 : n.equals("Titan") ? 0xFFD89A40 : n.equals("Enceladus") ? 0xFFF4F8FC
                        : n.equals("Uranus") ? 0xFFA8DCE4 : n.equals("Miranda") ? 0xFFB0B0AC : n.equals("Ariel") ? 0xFFC4C4C0
                        : n.equals("Umbriel") ? 0xFF5E5E5C : n.equals("Titania") ? 0xFFB4ACA4 : n.equals("Oberon") ? 0xFF8C847C
                        : n.equals("Neptune") ? 0xFF4C78D8 : n.equals("Triton") ? 0xFFE0C8C0
                        : n.equals("Pluto") ? 0xFFD0B49C : n.equals("Charon") ? 0xFFA0A0A0 : 0xFF5C8CFF;
    }
}
