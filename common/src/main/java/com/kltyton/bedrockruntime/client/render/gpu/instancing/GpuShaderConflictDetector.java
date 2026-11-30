package com.kltyton.bedrockruntime.client.render.gpu.instancing;

import java.lang.reflect.Method;

/**
 * Lightweight cached probe detecting active third-party shaderpacks (e.g. Iris / Oculus) so GPU
 * instanced/skinned batches cleanly fall back to standard render paths when incompatible custom
 * shader pipelines are active.
 */
public final class GpuShaderConflictDetector {
    private static boolean probed;
    private static Object irisApiInstance;
    private static Method isShaderPackInUseMethod;

    private GpuShaderConflictDetector() {
    }

    public static boolean isExternalShaderPackActive() {
        if (!probed) {
            probed = true;
            try {
                Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Method getInstance = apiClass.getMethod("getInstance");
                irisApiInstance = getInstance.invoke(null);
                isShaderPackInUseMethod = apiClass.getMethod("isShaderPackInUse");
            } catch (Throwable ignored) {
                irisApiInstance = null;
                isShaderPackInUseMethod = null;
            }
        }
        if (irisApiInstance == null || isShaderPackInUseMethod == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(isShaderPackInUseMethod.invoke(irisApiInstance));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
