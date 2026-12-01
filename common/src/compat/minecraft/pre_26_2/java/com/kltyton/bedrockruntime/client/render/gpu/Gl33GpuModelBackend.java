package com.kltyton.bedrockruntime.client.render.gpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.client.render.gpu.indirect.GpuInstanceCompactor;
import com.kltyton.bedrockruntime.client.render.gpu.indirect.IndirectDrawCommandBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuInstanceBatcher;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuModelRenderBackend;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstancedBatchKey;
import com.kltyton.bedrockruntime.client.render.gpu.memory.PersistentGeometryBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Native OpenGL 3.2 Core hardware-instanced & GPU-skinned model rendering backend for pre-26.2
 * Minecraft targets (26.1.2, 1.21.1, and 1.20.1).
 *
 * <p>Uses pure OpenGL 3.0/3.1/3.2 Core entry points only ({@code #version 150 core}, explicit
 * {@code glBindAttribLocation}, {@code GL_TEXTURE_BUFFER} indexed by {@code gl_InstanceID} for
 * per-instance transforms/colors/skinning offsets, {@code GL_TEXTURE_BUFFER} {@code GL_RGBA32F}
 * bone matrix palette, and {@code glDrawElementsInstanced}). Avoids {@code glVertexAttribDivisor}
 * completely so strict OpenGL 3.2 Core contexts (such as Fabric 1.20.1/1.21.1) never invoke a null
 * OpenGL 3.3 native function pointer and still execute full hardware instancing and GPU skinning.</p>
 */
public final class Gl33GpuModelBackend implements GpuModelRenderBackend {
    private static final int INSTANCE_TEXELS = 5;
    private static final int INSTANCE_STRIDE_BYTES = INSTANCE_TEXELS * 16;

    private static final String VERTEX_GLSL = """
            #version 150 core
            in vec3 Position;
            in vec3 Normal;
            in vec2 UV0;
            in uvec4 BoneIndices;
            in vec4 BoneWeights;

            uniform mat4 uModelView;
            uniform mat4 uProjection;
            uniform samplerBuffer uBonePalette;
            uniform samplerBuffer uInstanceBuffer;
            uniform float uFullbright;
            uniform int uBaseInstance;

            out vec2 vUv;
            out vec4 vColor;
            out vec3 vNormal;

            void applyBone(int baseTexel, uint boneIdx, float weight, vec3 bp, vec3 bn,
                           inout vec3 ap, inout vec3 an) {
                if (weight <= 0.0) return;
                int t = baseTexel + int(boneIdx) * 3;
                vec4 r0 = texelFetch(uBonePalette, t);
                vec4 r1 = texelFetch(uBonePalette, t + 1);
                vec4 r2 = texelFetch(uBonePalette, t + 2);
                vec4 p4 = vec4(bp, 1.0);
                ap += weight * vec3(dot(r0, p4), dot(r1, p4), dot(r2, p4));
                an += weight * vec3(dot(r0.xyz, bn), dot(r1.xyz, bn), dot(r2.xyz, bn));
            }

            void main() {
                int instBase = (gl_InstanceID + uBaseInstance) * 5;
                vec4 instMatRow0 = texelFetch(uInstanceBuffer, instBase);
                vec4 instMatRow1 = texelFetch(uInstanceBuffer, instBase + 1);
                vec4 instMatRow2 = texelFetch(uInstanceBuffer, instBase + 2);
                vec4 instColor   = texelFetch(uInstanceBuffer, instBase + 3);
                vec4 instMeta    = texelFetch(uInstanceBuffer, instBase + 4);

                vec3 mPos = Position;
                vec3 mNrm = Normal;
                if (instMeta.w > 0.5) {
                    int baseTexel = int(instMeta.z + 0.5);
                    vec3 sp = vec3(0.0);
                    vec3 sn = vec3(0.0);
                    applyBone(baseTexel, BoneIndices.x, BoneWeights.x, Position, Normal, sp, sn);
                    applyBone(baseTexel, BoneIndices.y, BoneWeights.y, Position, Normal, sp, sn);
                    applyBone(baseTexel, BoneIndices.z, BoneWeights.z, Position, Normal, sp, sn);
                    applyBone(baseTexel, BoneIndices.w, BoneWeights.w, Position, Normal, sp, sn);
                    mPos = sp;
                    float nl = length(sn);
                    mNrm = nl > 1e-5 ? (sn / nl) : Normal;
                }
                vec4 p4 = vec4(mPos, 1.0);
                vec3 instPos = vec3(dot(instMatRow0, p4), dot(instMatRow1, p4), dot(instMatRow2, p4));
                vec3 instNrm = vec3(dot(instMatRow0.xyz, mNrm), dot(instMatRow1.xyz, mNrm), dot(instMatRow2.xyz, mNrm));
                float len = length(instNrm);
                vNormal = len > 1e-5 ? (instNrm / len) : vec3(0.0, 1.0, 0.0);
                vUv = UV0;
                float blockLight = clamp(instMeta.x / 240.0, 0.0, 1.0);
                float skyLight = clamp(instMeta.y / 240.0, 0.0, 1.0);
                float shade = mix(0.25, 1.0, max(blockLight, skyLight));
                float dirLight = 0.65 + 0.35 * clamp(dot(vNormal, normalize(vec3(0.2, 1.0, -0.4))) * 0.5 + 0.5, 0.0, 1.0);
                float lit = mix(shade * dirLight, 1.0, clamp(uFullbright, 0.0, 1.0));
                vColor = vec4(instColor.rgb * lit, instColor.a);
                gl_Position = uProjection * uModelView * vec4(instPos, 1.0);
            }
            """;

    private static final String FRAGMENT_GLSL = """
            #version 150 core
            uniform sampler2D uSampler0;
            uniform float uAlphaCutoff;

            in vec2 vUv;
            in vec4 vColor;
            in vec3 vNormal;

            out vec4 fragColor;

            void main() {
                vec4 tex = texture(uSampler0, vUv) * vColor;
                if (uAlphaCutoff > 0.0 && tex.a < uAlphaCutoff) {
                    discard;
                }
                fragColor = tex;
            }
            """;

    private final Supplier<Matrix4f> modelViewSupplier;
    private final Supplier<Matrix4f> projectionSupplier;
    private final Function<String, Integer> textureIdResolver;

    private final Map<MeshKey, GlMesh> meshes = new ConcurrentHashMap<>();
    private final FloatBuffer matScratch = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private int programId;
    private int uModelViewLoc = -1;
    private int uProjectionLoc = -1;
    private int uSampler0Loc = -1;
    private int uBonePaletteLoc = -1;
    private int uInstanceBufferLoc = -1;
    private int uAlphaCutoffLoc = -1;
    private int uFullbrightLoc = -1;
    private int uBaseInstanceLoc = -1;
    private int instanceTbo;
    private int instanceTex;
    private int paletteTbo;
    private int paletteTex;
    private int indirectCmdBo;
    private GlMergedMesh mergedMesh;
    private boolean initialized;
    private boolean failed;

    public Gl33GpuModelBackend(Supplier<Matrix4f> modelViewSupplier,
                               Supplier<Matrix4f> projectionSupplier,
                               Function<String, Integer> textureIdResolver) {
        this.modelViewSupplier = modelViewSupplier;
        this.projectionSupplier = projectionSupplier;
        this.textureIdResolver = textureIdResolver;
    }

    public static void install(Supplier<Matrix4f> modelViewSupplier,
                               Supplier<Matrix4f> projectionSupplier,
                               Function<String, Integer> textureIdResolver) {
        GpuInstanceBatcher.installBackend(new Gl33GpuModelBackend(
                modelViewSupplier, projectionSupplier, textureIdResolver));
    }

    @Override
    public String backendName() {
        return "OpenGL-3.2-InstancedSkinned";
    }

    @Override
    public boolean isAvailable() {
        return !failed && hasRequiredCapabilities();
    }

    @Override
    public boolean supportsHardwareInstancing() {
        return isAvailable();
    }

    @Override
    public boolean supportsGpuSkinning() {
        return isAvailable();
    }

    @Override
    public boolean supportsOit() {
        return false;
    }

    @Override
    public boolean supportsIndirectMultiDraw() {
        if (!isAvailable()) {
            return false;
        }
        try {
            GLCapabilities caps = GL.getCapabilities();
            return caps != null && caps.OpenGL43 && caps.glMultiDrawElementsIndirect != 0L;
        } catch (IllegalStateException | UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    private static boolean hasRequiredCapabilities() {
        try {
            GLCapabilities caps = GL.getCapabilities();
            return caps != null
                    && caps.OpenGL30
                    && caps.OpenGL31
                    && caps.glGenVertexArrays != 0L
                    && caps.glBindVertexArray != 0L
                    && caps.glDeleteVertexArrays != 0L
                    && caps.glVertexAttribIPointer != 0L
                    && caps.glDrawElementsInstanced != 0L
                    && caps.glTexBuffer != 0L
                    && caps.glCreateShader != 0L
                    && caps.glCreateProgram != 0L
                    && caps.glBindAttribLocation != 0L
                    && caps.glBindFragDataLocation != 0L
                    && caps.glGenBuffers != 0L;
        } catch (IllegalStateException | UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    private boolean ensureInitialized() {
        if (failed) {
            return false;
        }
        if (!hasRequiredCapabilities()) {
            return false;
        }
        if (initialized) {
            return true;
        }
        initialized = true;
        try {
            int vs = compileShader(GL20.GL_VERTEX_SHADER, VERTEX_GLSL);
            int fs = compileShader(GL20.GL_FRAGMENT_SHADER, FRAGMENT_GLSL);
            int prog = GL20.glCreateProgram();
            GL20.glAttachShader(prog, vs);
            GL20.glAttachShader(prog, fs);
            GL20.glBindAttribLocation(prog, 0, "Position");
            GL20.glBindAttribLocation(prog, 1, "Normal");
            GL20.glBindAttribLocation(prog, 2, "UV0");
            GL20.glBindAttribLocation(prog, 3, "BoneIndices");
            GL20.glBindAttribLocation(prog, 4, "BoneWeights");
            GL30.glBindFragDataLocation(prog, 0, "fragColor");
            GL20.glLinkProgram(prog);
            int linked = GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS);
            GL20.glDeleteShader(vs);
            GL20.glDeleteShader(fs);
            if (linked == GL11.GL_FALSE) {
                String log = GL20.glGetProgramInfoLog(prog);
                GL20.glDeleteProgram(prog);
                throw new IllegalStateException("GL32 link failed: " + log);
            }
            this.programId = prog;
            this.uModelViewLoc = GL20.glGetUniformLocation(prog, "uModelView");
            this.uProjectionLoc = GL20.glGetUniformLocation(prog, "uProjection");
            this.uSampler0Loc = GL20.glGetUniformLocation(prog, "uSampler0");
            this.uBonePaletteLoc = GL20.glGetUniformLocation(prog, "uBonePalette");
            this.uInstanceBufferLoc = GL20.glGetUniformLocation(prog, "uInstanceBuffer");
            this.uAlphaCutoffLoc = GL20.glGetUniformLocation(prog, "uAlphaCutoff");
            this.uFullbrightLoc = GL20.glGetUniformLocation(prog, "uFullbright");
            this.uBaseInstanceLoc = GL20.glGetUniformLocation(prog, "uBaseInstance");
            this.instanceTbo = GL15.glGenBuffers();
            this.instanceTex = GL11.glGenTextures();
            this.paletteTbo = GL15.glGenBuffers();
            this.paletteTex = GL11.glGenTextures();
            this.indirectCmdBo = GL15.glGenBuffers();
            return true;
        } catch (Throwable t) {
            Constants.LOG.warn("OpenGL 3.2 GPU model backend unavailable, falling back to CPU: {}", t.getMessage());
            failed = true;
            return false;
        }
    }

    @Override
    public boolean drawInstancedBatch(InstancedBatchKey key, SkinnedMeshData mesh,
                                      List<InstanceData> instances, ByteBuffer bonePaletteBuffer) {
        if (failed || instances.isEmpty() || mesh.indexCount() == 0) {
            return false;
        }
        if (!ensureInitialized()) {
            return false;
        }
        Integer texGlId = textureIdResolver.apply(key.textureId());
        if (texGlId == null || texGlId <= 0) {
            return false;
        }
        Matrix4f mv = modelViewSupplier.get();
        Matrix4f proj = projectionSupplier.get();
        if (mv == null || proj == null) {
            return false;
        }

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevArrayBuf = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        boolean prevCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);

        try {
            GlMesh glMesh = getOrUploadMesh(mesh);

            ByteBuffer instBuf = ByteBuffer.allocateDirect(instances.size() * INSTANCE_STRIDE_BYTES)
                    .order(ByteOrder.nativeOrder());
            for (int i = 0; i < instances.size(); i++) {
                writeInstanceTexels(instances.get(i), instBuf);
            }
            instBuf.flip();
            GL15.glBindBuffer(GL31.GL_TEXTURE_BUFFER, instanceTbo);
            GL15.glBufferData(GL31.GL_TEXTURE_BUFFER, instBuf, GL15.GL_STREAM_DRAW);

            ByteBuffer palette = bonePaletteBuffer != null ? bonePaletteBuffer.duplicate() : identityPalette();
            GL15.glBindBuffer(GL31.GL_TEXTURE_BUFFER, paletteTbo);
            GL15.glBufferData(GL31.GL_TEXTURE_BUFFER, palette, GL15.GL_STREAM_DRAW);

            GL20.glUseProgram(programId);
            matScratch.clear();
            mv.get(matScratch);
            GL20.glUniformMatrix4fv(uModelViewLoc, false, matScratch);
            matScratch.clear();
            proj.get(matScratch);
            GL20.glUniformMatrix4fv(uProjectionLoc, false, matScratch);
            GL20.glUniform1i(uSampler0Loc, 0);
            GL20.glUniform1i(uBonePaletteLoc, 1);
            GL20.glUniform1i(uInstanceBufferLoc, 2);
            GL20.glUniform1f(uAlphaCutoffLoc, key.materialMode() == GpuMaterialMode.CUTOUT ? 0.1F : 0.0F);
            GL20.glUniform1f(uFullbrightLoc, key.materialMode() == GpuMaterialMode.EMISSIVE ? 1.0F : 0.0F);
            GL20.glUniform1i(uBaseInstanceLoc, 0);

            if (key.doubleSided()) GL11.glDisable(GL11.GL_CULL_FACE);
            else GL11.glEnable(GL11.GL_CULL_FACE);

            boolean emissive = key.materialMode() == GpuMaterialMode.EMISSIVE;
            boolean translucent = key.materialMode() == GpuMaterialMode.TRANSLUCENT
                    || key.materialMode() == GpuMaterialMode.OIT_TRANSLUCENT;
            if (emissive) {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
                GL11.glDepthMask(false);
            } else if (translucent) {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glDepthMask(false);
            } else {
                GL11.glDisable(GL11.GL_BLEND);
                GL11.glDepthMask(true);
            }

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texGlId);

            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, paletteTex);
            GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_RGBA32F, paletteTbo);

            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, instanceTex);
            GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_RGBA32F, instanceTbo);

            GL30.glBindVertexArray(glMesh.vao);
            GL31.glDrawElementsInstanced(GL11.GL_TRIANGLES, glMesh.indexCount, GL11.GL_UNSIGNED_INT, 0L, instances.size());
            return true;
        } catch (RuntimeException exception) {
            Constants.LOG.warn("OpenGL 3.2 GPU batch '{}' fell back to CPU: {}", key.meshId(), exception.getMessage());
            return false;
        } finally {
            GL30.glBindVertexArray(prevVao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuf);
            GL15.glBindBuffer(GL31.GL_TEXTURE_BUFFER, 0);
            GL20.glUseProgram(prevProgram);
            GL13.glActiveTexture(prevActiveTex);
            if (prevCull) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
            if (prevBlend) GL11.glEnable(GL11.GL_BLEND); else GL11.glDisable(GL11.GL_BLEND);
            GL11.glDepthMask(prevDepthMask);
        }
    }

    @Override
    public boolean drawIndirectMultiBatch(PersistentGeometryBuffer.MergedBuffers mergedGeometry,
                                          GpuInstanceCompactor.CompactedDrawPayload payload,
                                          GpuInstanceCompactor.PipelineDrawGroup drawGroup,
                                          ByteBuffer bonePaletteBuffer) {
        if (!supportsIndirectMultiDraw() || mergedGeometry == null || payload == null || drawGroup == null
                || drawGroup.commandCount() <= 0 || drawGroup.instanceCount() <= 0) {
            return false;
        }
        if (!ensureInitialized()) {
            return false;
        }
        Integer texGlId = textureIdResolver.apply(drawGroup.pipelineGroup().textureId());
        if (texGlId == null || texGlId <= 0) {
            return false;
        }
        Matrix4f mv = modelViewSupplier.get();
        Matrix4f proj = projectionSupplier.get();
        if (mv == null || proj == null) {
            return false;
        }

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevArrayBuf = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        boolean prevCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);

        try {
            GlMergedMesh gm = getOrUploadMergedMesh(mergedGeometry);
            List<InstanceData> dense = payload.denseInstances();
            ByteBuffer instBuf = ByteBuffer.allocateDirect(dense.size() * INSTANCE_STRIDE_BYTES)
                    .order(ByteOrder.nativeOrder());
            for (int i = 0; i < dense.size(); i++) {
                writeInstanceTexels(dense.get(i), instBuf);
            }
            instBuf.flip();
            GL15.glBindBuffer(GL31.GL_TEXTURE_BUFFER, instanceTbo);
            GL15.glBufferData(GL31.GL_TEXTURE_BUFFER, instBuf, GL15.GL_STREAM_DRAW);

            ByteBuffer palette = bonePaletteBuffer != null ? bonePaletteBuffer.duplicate() : identityPalette();
            GL15.glBindBuffer(GL31.GL_TEXTURE_BUFFER, paletteTbo);
            GL15.glBufferData(GL31.GL_TEXTURE_BUFFER, palette, GL15.GL_STREAM_DRAW);

            GL20.glUseProgram(programId);
            matScratch.clear();
            mv.get(matScratch);
            GL20.glUniformMatrix4fv(uModelViewLoc, false, matScratch);
            matScratch.clear();
            proj.get(matScratch);
            GL20.glUniformMatrix4fv(uProjectionLoc, false, matScratch);
            GL20.glUniform1i(uSampler0Loc, 0);
            GL20.glUniform1i(uBonePaletteLoc, 1);
            GL20.glUniform1i(uInstanceBufferLoc, 2);

            GpuMaterialMode mode = drawGroup.pipelineGroup().materialMode();
            GL20.glUniform1f(uAlphaCutoffLoc, mode == GpuMaterialMode.CUTOUT ? 0.1F : 0.0F);
            GL20.glUniform1f(uFullbrightLoc, mode == GpuMaterialMode.EMISSIVE ? 1.0F : 0.0F);

            if (drawGroup.pipelineGroup().doubleSided()) GL11.glDisable(GL11.GL_CULL_FACE);
            else GL11.glEnable(GL11.GL_CULL_FACE);

            if (mode == GpuMaterialMode.EMISSIVE) {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
                GL11.glDepthMask(false);
            } else if (mode == GpuMaterialMode.TRANSLUCENT || mode == GpuMaterialMode.OIT_TRANSLUCENT) {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glDepthMask(false);
            } else {
                GL11.glDisable(GL11.GL_BLEND);
                GL11.glDepthMask(true);
            }

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texGlId);

            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, paletteTex);
            GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_RGBA32F, paletteTbo);

            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, instanceTex);
            GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_RGBA32F, instanceTbo);

            GL30.glBindVertexArray(gm.vao);
            // Upload indirect command buffer for GL 4.3 MultiDrawElementsIndirect
            ByteBuffer allCmds = payload.indirectCommandBytes().duplicate();
            int cmdStartBytes = drawGroup.commandOffset() * IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES;
            int cmdBytes = drawGroup.commandCount() * IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES;
            allCmds.position(cmdStartBytes);
            allCmds.limit(cmdStartBytes + cmdBytes);
            ByteBuffer slice = ByteBuffer.allocateDirect(cmdBytes).order(ByteOrder.nativeOrder());
            slice.put(allCmds);
            slice.flip();

            // Since #version 150 core lacks gl_BaseInstance, issue single-command indirect or per-command baseInstance uniform
            if (drawGroup.commandCount() == 1) {
                IndirectDrawCommandBuffer.Command cmd = payload.indirectCommands().get(drawGroup.commandOffset());
                GL20.glUniform1i(uBaseInstanceLoc, cmd.firstInstance());
                GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectCmdBo);
                GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, slice, GL15.GL_STREAM_DRAW);
                GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, 0L, 1,
                        IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES);
                GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
            } else {
                GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectCmdBo);
                GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, slice, GL15.GL_STREAM_DRAW);
                for (int i = 0; i < drawGroup.commandCount(); i++) {
                    IndirectDrawCommandBuffer.Command cmd = payload.indirectCommands().get(drawGroup.commandOffset() + i);
                    GL20.glUniform1i(uBaseInstanceLoc, cmd.firstInstance());
                    GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT,
                            (long) i * IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES, 1,
                            IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES);
                }
                GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
            }
            return true;
        } catch (RuntimeException exception) {
            Constants.LOG.warn("OpenGL 4.3 Indirect Multi-Draw fell back: {}", exception.getMessage());
            return false;
        } finally {
            GL30.glBindVertexArray(prevVao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuf);
            GL15.glBindBuffer(GL31.GL_TEXTURE_BUFFER, 0);
            GL20.glUseProgram(prevProgram);
            GL13.glActiveTexture(prevActiveTex);
            if (prevCull) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
            if (prevBlend) GL11.glEnable(GL11.GL_BLEND); else GL11.glDisable(GL11.GL_BLEND);
            GL11.glDepthMask(prevDepthMask);
        }
    }

    private GlMergedMesh getOrUploadMergedMesh(PersistentGeometryBuffer.MergedBuffers merged) {
        if (mergedMesh != null && mergedMesh.generation == merged.generation()) {
            return mergedMesh;
        }
        if (mergedMesh != null) {
            GL30.glDeleteVertexArrays(mergedMesh.vao);
            GL15.glDeleteBuffers(mergedMesh.vbo);
            GL15.glDeleteBuffers(mergedMesh.ebo);
            mergedMesh = null;
        }
        int vao = GL30.glGenVertexArrays();
        int vbo = GL15.glGenBuffers();
        int ebo = GL15.glGenBuffers();

        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, merged.vertexBuffer().duplicate(), GL15.GL_STATIC_DRAW);

        int stride = SkinnedMeshData.VERTEX_STRIDE_BYTES;
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_POSITION);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 3, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_NORMAL);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_UV0);
        GL20.glEnableVertexAttribArray(3);
        GL30.glVertexAttribIPointer(3, 4, GL11.GL_UNSIGNED_SHORT, stride, SkinnedMeshData.OFFSET_BONE_INDICES);
        GL20.glEnableVertexAttribArray(4);
        GL20.glVertexAttribPointer(4, 4, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_BONE_WEIGHTS);

        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, merged.indexBuffer().duplicate(), GL15.GL_STATIC_DRAW);
        GL30.glBindVertexArray(0);

        mergedMesh = new GlMergedMesh(merged.generation(), vao, vbo, ebo);
        return mergedMesh;
    }

    private static void writeInstanceTexels(InstanceData data, ByteBuffer out) {
        Matrix4f m = data.modelMatrix();
        // Texel 0..2: 3x4 row-major affine matrix
        out.putFloat(m.m00()).putFloat(m.m10()).putFloat(m.m20()).putFloat(m.m30());
        out.putFloat(m.m01()).putFloat(m.m11()).putFloat(m.m21()).putFloat(m.m31());
        out.putFloat(m.m02()).putFloat(m.m12()).putFloat(m.m22()).putFloat(m.m32());
        // Texel 3: normalized RGBA color
        int argb = data.argbColor();
        float a = ((argb >>> 24) & 0xFF) / 255.0F;
        float r = ((argb >>> 16) & 0xFF) / 255.0F;
        float g = ((argb >>> 8) & 0xFF) / 255.0F;
        float b = (argb & 0xFF) / 255.0F;
        out.putFloat(r).putFloat(g).putFloat(b).putFloat(a);
        // Texel 4: (blockLight, skyLight, skinPaletteTexelOffset, isSkinnedFlag)
        int lightPacked = data.lightPacked();
        float blockLight = (float) (lightPacked & 0xFFFF);
        float skyLight = (float) ((lightPacked >>> 16) & 0xFFFF);
        boolean skinned = data.isSkinned();
        out.putFloat(blockLight)
                .putFloat(skyLight)
                .putFloat(skinned ? (float) data.skinPaletteTexelOffset() : 0.0F)
                .putFloat(skinned ? 1.0F : 0.0F);
    }

    private GlMesh getOrUploadMesh(SkinnedMeshData mesh) {
        MeshKey key = new MeshKey(mesh.meshId(), mesh.generation());
        GlMesh existing = meshes.get(key);
        if (existing != null) {
            return existing;
        }
        int vao = GL30.glGenVertexArrays();
        int vbo = GL15.glGenBuffers();
        int ebo = GL15.glGenBuffers();

        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, mesh.createVertexBuffer(), GL15.GL_STATIC_DRAW);

        int stride = SkinnedMeshData.VERTEX_STRIDE_BYTES;
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_POSITION);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 3, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_NORMAL);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_UV0);
        GL20.glEnableVertexAttribArray(3);
        GL30.glVertexAttribIPointer(3, 4, GL11.GL_UNSIGNED_SHORT, stride, SkinnedMeshData.OFFSET_BONE_INDICES);
        GL20.glEnableVertexAttribArray(4);
        GL20.glVertexAttribPointer(4, 4, GL11.GL_FLOAT, false, stride, SkinnedMeshData.OFFSET_BONE_WEIGHTS);

        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, mesh.createIndexBuffer(), GL15.GL_STATIC_DRAW);
        GL30.glBindVertexArray(0);

        GlMesh created = new GlMesh(vao, vbo, ebo, mesh.indexCount());
        meshes.put(key, created);
        return created;
    }

    @Override
    public void releaseAll() {
        if (!hasRequiredCapabilities()) {
            meshes.clear();
            programId = 0;
            instanceTbo = 0;
            instanceTex = 0;
            paletteTbo = 0;
            paletteTex = 0;
            indirectCmdBo = 0;
            mergedMesh = null;
            initialized = false;
            return;
        }
        for (GlMesh m : meshes.values()) {
            GL30.glDeleteVertexArrays(m.vao);
            GL15.glDeleteBuffers(m.vbo);
            GL15.glDeleteBuffers(m.ebo);
        }
        meshes.clear();
        if (programId != 0) { GL20.glDeleteProgram(programId); programId = 0; }
        if (instanceTbo != 0) { GL15.glDeleteBuffers(instanceTbo); instanceTbo = 0; }
        if (instanceTex != 0) { GL11.glDeleteTextures(instanceTex); instanceTex = 0; }
        if (paletteTbo != 0) { GL15.glDeleteBuffers(paletteTbo); paletteTbo = 0; }
        if (paletteTex != 0) { GL11.glDeleteTextures(paletteTex); paletteTex = 0; }
        if (indirectCmdBo != 0) { GL15.glDeleteBuffers(indirectCmdBo); indirectCmdBo = 0; }
        if (mergedMesh != null) {
            GL30.glDeleteVertexArrays(mergedMesh.vao);
            GL15.glDeleteBuffers(mergedMesh.vbo);
            GL15.glDeleteBuffers(mergedMesh.ebo);
            mergedMesh = null;
        }
        initialized = false;
    }

    private static int compileShader(int type, String source) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, source);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(id);
            GL20.glDeleteShader(id);
            throw new IllegalStateException("Shader compile failed: " + log);
        }
        return id;
    }

    private static ByteBuffer identityPalette() {
        ByteBuffer buf = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder());
        buf.putFloat(1).putFloat(0).putFloat(0).putFloat(0);
        buf.putFloat(0).putFloat(1).putFloat(0).putFloat(0);
        buf.putFloat(0).putFloat(0).putFloat(1).putFloat(0);
        buf.flip();
        return buf;
    }

    private record MeshKey(String id, long generation) { }
    private record GlMesh(int vao, int vbo, int ebo, int indexCount) { }
    private record GlMergedMesh(long generation, int vao, int vbo, int ebo) { }
}
