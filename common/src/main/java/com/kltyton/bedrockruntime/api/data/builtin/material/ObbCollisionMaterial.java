package com.kltyton.bedrockruntime.api.data.builtin.material;

import java.util.Objects;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * Per-bone physical collision material defining friction, restitution, surface-velocity coupling,
 * and density for OBB contact solving (K29).
 *
 * <p>Note: {@link #DEFAULT} keeps {@code restitution = 0.0} to prevent unwanted trampoline bouncing
 * on standard hard surfaces; restitution only activates when explicitly configured.</p>
 */
public record ObbCollisionMaterial(
        double staticFriction,
        double dynamicFriction,
        double restitution,
        double surfaceVelocityScale,
        double density,
        String materialTag) {

    public static final ObbCollisionMaterial DEFAULT = new ObbCollisionMaterial(0.55, 0.42, 0.0, 1.0, 1.0, "default");
    public static final ObbCollisionMaterial ICE = new ObbCollisionMaterial(0.06, 0.04, 0.0, 1.0, 0.92, "ice");
    public static final ObbCollisionMaterial METAL = new ObbCollisionMaterial(0.45, 0.32, 0.15, 1.0, 7.8, "metal");
    public static final ObbCollisionMaterial RUBBER = new ObbCollisionMaterial(0.92, 0.80, 0.65, 1.0, 1.2, "rubber");
    public static final ObbCollisionMaterial CONVEYOR = new ObbCollisionMaterial(0.85, 0.75, 0.0, 1.0, 1.5, "conveyor");

    public static final Codec<ObbCollisionMaterial> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.DOUBLE.optionalFieldOf("static_friction", 0.55).forGetter(ObbCollisionMaterial::staticFriction),
            Codec.DOUBLE.optionalFieldOf("dynamic_friction", 0.42).forGetter(ObbCollisionMaterial::dynamicFriction),
            Codec.DOUBLE.optionalFieldOf("restitution", 0.0).forGetter(ObbCollisionMaterial::restitution),
            Codec.DOUBLE.optionalFieldOf("surface_velocity_scale", 1.0).forGetter(ObbCollisionMaterial::surfaceVelocityScale),
            Codec.DOUBLE.optionalFieldOf("density", 1.0).forGetter(ObbCollisionMaterial::density),
            Codec.STRING.optionalFieldOf("material_tag", "default").forGetter(ObbCollisionMaterial::materialTag)
    ).apply(instance, ObbCollisionMaterial::new));

    public ObbCollisionMaterial {
        staticFriction = clamp(staticFriction, 0.0, 2.0);
        dynamicFriction = clamp(dynamicFriction, 0.0, staticFriction);
        restitution = clamp(restitution, 0.0, 0.98);
        surfaceVelocityScale = clamp(surfaceVelocityScale, 0.0, 4.0);
        density = Double.isFinite(density) && density > 1.0E-4 ? density : 1.0;
        materialTag = materialTag == null || materialTag.isBlank() ? "default" : materialTag;
    }

    /** Combines two surface materials using geometric-mean friction and max restitution. */
    public static ObbCollisionMaterial combine(ObbCollisionMaterial a, ObbCollisionMaterial b) {
        ObbCollisionMaterial left = a == null ? DEFAULT : a;
        ObbCollisionMaterial right = b == null ? DEFAULT : b;
        double statFric = Math.sqrt(left.staticFriction * right.staticFriction);
        double dynFric = Math.sqrt(left.dynamicFriction * right.dynamicFriction);
        double rest = Math.max(left.restitution, right.restitution);
        double surfScale = Math.max(left.surfaceVelocityScale, right.surfaceVelocityScale);
        double avgDensity = 0.5 * (left.density + right.density);
        return new ObbCollisionMaterial(statFric, Math.min(statFric, dynFric), rest, surfScale, avgDensity,
                left.materialTag + "+" + right.materialTag);
    }

    private static double clamp(double v, double min, double max) {
        if (!Double.isFinite(v)) {
            return min;
        }
        return Math.max(min, Math.min(max, v));
    }
}
