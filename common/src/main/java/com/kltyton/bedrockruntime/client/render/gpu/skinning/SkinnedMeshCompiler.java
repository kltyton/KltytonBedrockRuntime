package com.kltyton.bedrockruntime.client.render.gpu.skinning;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;
import com.kltyton.bedrockruntime.model.bedrock.BedrockCube;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.definition.ModelBone;
import com.kltyton.bedrockruntime.model.definition.ModelGeometry;
import com.kltyton.bedrockruntime.model.definition.ModelGeometryPart;

import net.minecraft.world.phys.AABB;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Compiles a {@link ModelGeometry} or {@link BedrockModelAsset} (cubes + {@code poly_mesh} +
 * optional smooth 4-bone weights) into a single static {@link SkinnedMeshData} buffer for GPU skinning.
 */
public final class SkinnedMeshCompiler {
    /** Optional per-vertex smooth skinning weights (up to 4 bone influences normalized to sum 1.0). */
    public record VertexSkinWeights(int b0, int b1, int b2, int b3, float w0, float w1, float w2, float w3) {
        public static VertexSkinWeights rigid(int boneIndex) {
            return new VertexSkinWeights(boneIndex, 0, 0, 0, 1.0F, 0.0F, 0.0F, 0.0F);
        }

        public VertexSkinWeights normalized() {
            float sum = Math.max(0.0F, w0) + Math.max(0.0F, w1) + Math.max(0.0F, w2) + Math.max(0.0F, w3);
            if (sum <= 1.0E-6F) {
                return new VertexSkinWeights(b0, 0, 0, 0, 1.0F, 0.0F, 0.0F, 0.0F);
            }
            float inv = 1.0F / sum;
            return new VertexSkinWeights(b0, b1, b2, b3,
                    Math.max(0.0F, w0) * inv, Math.max(0.0F, w1) * inv,
                    Math.max(0.0F, w2) * inv, Math.max(0.0F, w3) * inv);
        }
    }

    private SkinnedMeshCompiler() {
    }

    public static SkinnedMeshData compile(BedrockModelAsset asset) {
        return compile(asset, Map.of());
    }

    public static SkinnedMeshData compile(BedrockModelAsset asset,
                                          Map<String, List<VertexSkinWeights>> smoothWeightsByBone) {
        Objects.requireNonNull(asset, "asset");
        ModelGeometry geometry = asset.geometry();
        int boneCount = geometry.boneCount();
        Matrix4f[] inverseBinds = computeInverseBindMatrices(geometry);

        MeshAccumulator acc = new MeshAccumulator();
        for (int boneIndex = 0; boneIndex < boneCount; boneIndex++) {
            ModelBone bone = geometry.bones().get(boneIndex);
            Matrix4f globalBind = geometry.globalBindTransform(bone.name());
            VertexSkinWeights rigid = VertexSkinWeights.rigid(boneIndex);

            // Emit cubes in bind-model space weighted rigidly to boneIndex.
            List<BedrockCube> cubes = asset.cubes(bone.name());
            for (BedrockCube cube : cubes) {
                Matrix4f cubeBind = new Matrix4f(globalBind).mul(cube.localTransform());
                emitCube(acc, cube.localBounds(), cubeBind, rigid);
            }

            // Emit TriangleMesh parts (poly_mesh / texture_meshes) with optional smooth multi-bone weights.
            List<VertexSkinWeights> customWeights = smoothWeightsByBone == null
                    ? null : smoothWeightsByBone.get(bone.name());
            for (ModelGeometryPart part : bone.parts()) {
                Matrix4f partBind = new Matrix4f(globalBind).mul(part.localTransform());
                emitTriangleMesh(acc, part.mesh(), partBind, rigid, customWeights);
            }
        }
        return acc.finish(asset.resourceId(), asset.generation(), boneCount, inverseBinds);
    }

    public static SkinnedMeshData compileStaticMesh(String meshId, long generation, TriangleMesh mesh) {
        Objects.requireNonNull(meshId, "meshId");
        Objects.requireNonNull(mesh, "mesh");
        MeshAccumulator acc = new MeshAccumulator();
        emitTriangleMesh(acc, mesh, new Matrix4f(), VertexSkinWeights.rigid(0), null);
        return acc.finish(meshId, generation, 1, new Matrix4f[]{ new Matrix4f() });
    }

    public static Matrix4f[] computeInverseBindMatrices(ModelGeometry geometry) {
        int n = geometry.boneCount();
        Matrix4f[] inverse = new Matrix4f[n];
        for (int i = 0; i < n; i++) {
            Matrix4f bind = geometry.globalBindTransform(geometry.bones().get(i).name());
            float det = bind.determinant();
            if (Float.isFinite(det) && Math.abs(det) > 1.0E-12F) {
                inverse[i] = new Matrix4f(bind).invert();
            } else {
                inverse[i] = new Matrix4f();
            }
        }
        return inverse;
    }

    private static void emitTriangleMesh(MeshAccumulator acc, TriangleMesh mesh, Matrix4f bindTransform,
                                         VertexSkinWeights defaultWeights,
                                         List<VertexSkinWeights> customWeights) {
        Matrix3f normalMat = new Matrix3f(bindTransform);
        if (Math.abs(normalMat.determinant()) > 1.0E-12F) {
            normalMat.invert().transpose();
        }
        Vector3f p = new Vector3f();
        Vector3f n = new Vector3f();

        int triCount = mesh.triangleCount();
        for (int t = 0; t < triCount; t++) {
            int[] outVerts = new int[3];
            for (int c = 0; c < 3; c++) {
                int pi = mesh.positionIndex(t, c);
                p.set(mesh.x(t, c), mesh.y(t, c), mesh.z(t, c));
                bindTransform.transformPosition(p);
                n.set(mesh.nx(t, c), mesh.ny(t, c), mesh.nz(t, c));
                normalMat.transform(n);
                if (n.lengthSquared() > 1.0E-12F) n.normalize();
                else n.set(0.0F, 1.0F, 0.0F);
                float u = mesh.u(t, c);
                float v = mesh.v(t, c);
                VertexSkinWeights w = (customWeights != null && pi < customWeights.size())
                        ? customWeights.get(pi).normalized() : defaultWeights;
                outVerts[c] = acc.addVertex(p.x, p.y, p.z, n.x, n.y, n.z, u, v, w);
            }
            acc.addTriangle(outVerts[0], outVerts[1], outVerts[2]);
        }
    }

    private static void emitCube(MeshAccumulator acc, AABB b, Matrix4f transform, VertexSkinWeights weights) {
        float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ;
        float x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
        Matrix3f normalMat = new Matrix3f(transform);
        if (Math.abs(normalMat.determinant()) > 1.0E-12F) {
            normalMat.invert().transpose();
        }
        // 6 faces of the cube
        emitQuad(acc, transform, normalMat, weights, 0, 0, -1,
                x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0);
        emitQuad(acc, transform, normalMat, weights, 0, 0, 1,
                x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        emitQuad(acc, transform, normalMat, weights, -1, 0, 0,
                x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
        emitQuad(acc, transform, normalMat, weights, 1, 0, 0,
                x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1);
        emitQuad(acc, transform, normalMat, weights, 0, 1, 0,
                x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0);
        emitQuad(acc, transform, normalMat, weights, 0, -1, 0,
                x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
    }

    private static void emitQuad(MeshAccumulator acc, Matrix4f transform, Matrix3f normalMat,
                                 VertexSkinWeights weights, float nx, float ny, float nz,
                                 float ax, float ay, float az, float bx, float by, float bz,
                                 float cx, float cy, float cz, float dx, float dy, float dz) {
        Vector3f n = normalMat.transform(new Vector3f(nx, ny, nz));
        if (n.lengthSquared() > 1.0E-12F) n.normalize();
        else n.set(0.0F, 1.0F, 0.0F);
        Vector3f va = transform.transformPosition(new Vector3f(ax, ay, az));
        Vector3f vb = transform.transformPosition(new Vector3f(bx, by, bz));
        Vector3f vc = transform.transformPosition(new Vector3f(cx, cy, cz));
        Vector3f vd = transform.transformPosition(new Vector3f(dx, dy, dz));

        int i0 = acc.addVertex(va.x, va.y, va.z, n.x, n.y, n.z, 0.0F, 1.0F, weights);
        int i1 = acc.addVertex(vb.x, vb.y, vb.z, n.x, n.y, n.z, 1.0F, 1.0F, weights);
        int i2 = acc.addVertex(vc.x, vc.y, vc.z, n.x, n.y, n.z, 1.0F, 0.0F, weights);
        int i3 = acc.addVertex(vd.x, vd.y, vd.z, n.x, n.y, n.z, 0.0F, 0.0F, weights);
        acc.addTriangle(i0, i1, i2);
        acc.addTriangle(i0, i2, i3);
    }

    private static final class MeshAccumulator {
        private final List<Vertex> vertices = new ArrayList<>();
        private final List<Integer> indices = new ArrayList<>();

        int addVertex(float px, float py, float pz, float nx, float ny, float nz, float u, float v,
                      VertexSkinWeights w) {
            int idx = vertices.size();
            vertices.add(new Vertex(px, py, pz, nx, ny, nz, u, v, w));
            return idx;
        }

        void addTriangle(int i0, int i1, int i2) {
            indices.add(i0);
            indices.add(i1);
            indices.add(i2);
        }

        SkinnedMeshData finish(String meshId, long generation, int boneCount, Matrix4f[] inverseBinds) {
            byte[] bytes = new byte[vertices.size() * SkinnedMeshData.VERTEX_STRIDE_BYTES];
            ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
            for (int i = 0; i < vertices.size(); i++) {
                Vertex v = vertices.get(i);
                buf.putFloat(v.px).putFloat(v.py).putFloat(v.pz);
                buf.putFloat(v.nx).putFloat(v.ny).putFloat(v.nz);
                buf.putFloat(v.u).putFloat(v.v);
                buf.putShort((short) (v.w.b0() & 0xFFFF));
                buf.putShort((short) (v.w.b1() & 0xFFFF));
                buf.putShort((short) (v.w.b2() & 0xFFFF));
                buf.putShort((short) (v.w.b3() & 0xFFFF));
                buf.putFloat(v.w.w0()).putFloat(v.w.w1()).putFloat(v.w.w2()).putFloat(v.w.w3());
            }
            int[] idxArr = new int[indices.size()];
            for (int i = 0; i < idxArr.length; i++) {
                idxArr[i] = indices.get(i);
            }
            return new SkinnedMeshData(meshId, generation, vertices.size(), boneCount, bytes, idxArr, inverseBinds);
        }
    }

    private record Vertex(float px, float py, float pz, float nx, float ny, float nz, float u, float v,
                          VertexSkinWeights w) {
    }
}
