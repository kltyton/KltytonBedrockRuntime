package com.kltyton.bedrockruntime.client.render.gpu.material;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

/**
 * Sorts and merges cross-entity, cross-instance render submissions by {@link GpuMaterialKey} (K08).
 *
 * <p>Automatically emits a companion fullbright {@link GpuMaterialMode#EMISSIVE} batch whenever an
 * item specifies an optional {@code _e.png} emissive texture.</p>
 */
public final class MaterialBatchSorter {
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;

    private final Map<GpuMaterialKey, MutableBatch> batches = new TreeMap<>();

    public void reset() {
        batches.clear();
    }

    public void submit(GpuMaterialKey key, SkinnedMeshData mesh, InstanceData instance, String optionalEmissiveTextureId) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(mesh, "mesh");
        Objects.requireNonNull(instance, "instance");
        batches.computeIfAbsent(key, ignored -> new MutableBatch(mesh)).instances.add(instance);

        if (optionalEmissiveTextureId != null && !optionalEmissiveTextureId.isBlank()) {
            GpuMaterialKey emissiveKey = new GpuMaterialKey(
                    GpuMaterialMode.EMISSIVE,
                    optionalEmissiveTextureId,
                    key.doubleSided(),
                    key.meshId(),
                    key.meshGeneration(),
                    key.lodLevel());
            InstanceData fullbrightInstance = new InstanceData(
                    instance.modelMatrix(),
                    instance.argbColor(),
                    instance.overlayPacked(),
                    FULLBRIGHT_LIGHT,
                    instance.skinPaletteTexelOffset());
            batches.computeIfAbsent(emissiveKey, ignored -> new MutableBatch(mesh)).instances.add(fullbrightInstance);
        }
    }

    /** Returns sorted immutable material batches ordered by stage -> texture -> cull -> mesh -> LOD. */
    public List<SortedBatch> buildSortedBatches() {
        if (batches.isEmpty()) {
            return List.of();
        }
        List<SortedBatch> result = new ArrayList<>(batches.size());
        for (Map.Entry<GpuMaterialKey, MutableBatch> entry : batches.entrySet()) {
            MutableBatch mb = entry.getValue();
            if (!mb.instances.isEmpty()) {
                result.add(new SortedBatch(entry.getKey(), mb.mesh, List.copyOf(mb.instances)));
            }
        }
        return List.copyOf(result);
    }

    public record SortedBatch(GpuMaterialKey key, SkinnedMeshData mesh, List<InstanceData> instances) {
    }

    private static final class MutableBatch {
        final SkinnedMeshData mesh;
        final List<InstanceData> instances = new ArrayList<>(8);

        MutableBatch(SkinnedMeshData mesh) {
            this.mesh = mesh;
        }
    }
}
