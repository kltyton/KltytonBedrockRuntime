package com.kltyton.bedrockruntime.geometry.spatial;

import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Compact flat-array binary AABB Bounding Volume Hierarchy over an entity's OBB parts.
 *
 * <p>Supports zero-allocation bottom-up {@link #refit(List)} across animation frames, dual-tree
 * overlap queries against another BVH, AABB queries, and slab-pruned segment queries.</p>
 */
public final class ObbBvhTree {
    private static final int EMPTY_NODE = -1;

    public static final double DEFAULT_MAX_SAH_DEGRADATION = 1.65;

    public enum RefitStatus {
        REFITTED,
        REBUILD_COUNT_MISMATCH,
        REBUILD_SAH_DEGRADED
    }

    private final int leafCount;
    private final int nodeCount;
    private final double baselineSahCost;
    private final double[] minX;
    private final double[] minY;
    private final double[] minZ;
    private final double[] maxX;
    private final double[] maxY;
    private final double[] maxZ;
    private final int[] leftChild;
    private final int[] rightChild;
    private final int[] leafPartIndex;
    private final int[] leafNodeForPart;

    private ObbBvhTree(int leafCount, int nodeCount, double[] minX, double[] minY, double[] minZ,
                       double[] maxX, double[] maxY, double[] maxZ,
                       int[] leftChild, int[] rightChild, int[] leafPartIndex, int[] leafNodeForPart) {
        this.leafCount = leafCount;
        this.nodeCount = nodeCount;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.leftChild = leftChild;
        this.rightChild = rightChild;
        this.leafPartIndex = leafPartIndex;
        this.leafNodeForPart = leafNodeForPart;
        this.baselineSahCost = computeSahCost();
    }

    public static ObbBvhTree build(List<ObbGeometry> parts) {
        Objects.requireNonNull(parts, "parts");
        int count = parts.size();
        if (count == 0) {
            return new ObbBvhTree(0, 0, new double[0], new double[0], new double[0],
                    new double[0], new double[0], new double[0],
                    new int[0], new int[0], new int[0], new int[0]);
        }
        AABB[] boxes = new AABB[count];
        double[] cx = new double[count];
        double[] cy = new double[count];
        double[] cz = new double[count];
        int[] indices = new int[count];
        for (int i = 0; i < count; i++) {
            AABB box = parts.get(i).worldBounds();
            boxes[i] = box;
            cx[i] = (box.minX + box.maxX) * 0.5;
            cy[i] = (box.minY + box.maxY) * 0.5;
            cz[i] = (box.minZ + box.maxZ) * 0.5;
            indices[i] = i;
        }
        int maxNodes = Math.max(1, count * 2 - 1);
        Builder builder = new Builder(maxNodes, count, boxes, cx, cy, cz, indices);
        builder.buildNode(0, count);
        return builder.finish();
    }

    public int leafCount() {
        return leafCount;
    }

    public boolean isEmpty() {
        return nodeCount == 0;
    }

    public AABB rootBounds() {
        if (nodeCount == 0) {
            return new AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        }
        return new AABB(minX[0], minY[0], minZ[0], maxX[0], maxY[0], maxZ[0]);
    }

    /**
     * Refits all node AABBs in place when the part count is unchanged. Returns false if a rebuild is required.
     */
    public boolean refit(List<ObbGeometry> parts) {
        if (parts.size() != leafCount) {
            return false;
        }
        for (int i = 0; i < leafCount; i++) {
            int node = leafNodeForPart[i];
            AABB box = parts.get(i).worldBounds();
            minX[node] = box.minX;
            minY[node] = box.minY;
            minZ[node] = box.minZ;
            maxX[node] = box.maxX;
            maxY[node] = box.maxY;
            maxZ[node] = box.maxZ;
        }
        for (int node = nodeCount - 1; node >= 0; node--) {
            int left = leftChild[node];
            if (left == EMPTY_NODE) {
                continue;
            }
            int right = rightChild[node];
            minX[node] = Math.min(minX[left], minX[right]);
            minY[node] = Math.min(minY[left], minY[right]);
            minZ[node] = Math.min(minZ[left], minZ[right]);
            maxX[node] = Math.max(maxX[left], maxX[right]);
            maxY[node] = Math.max(maxY[left], maxY[right]);
            maxZ[node] = Math.max(maxZ[left], maxZ[right]);
        }
        return true;
    }

    /** Computes the normalized Surface Area Heuristic (SAH) traversal cost of this BVH (K16). */
    public double sahCost() {
        return computeSahCost();
    }

    public double baselineSahCost() {
        return baselineSahCost;
    }

    public double sahDegradationRatio() {
        if (baselineSahCost <= 1.0E-9) {
            return 1.0;
        }
        return computeSahCost() / baselineSahCost;
    }

    /**
     * Refits all node AABBs in place and checks whether SAH quality degraded past
     * {@code maxDegradationRatio} (K16).
     */
    public RefitStatus refitAdaptive(List<ObbGeometry> parts, double maxDegradationRatio) {
        if (!refit(parts)) {
            return RefitStatus.REBUILD_COUNT_MISMATCH;
        }
        if (leafCount <= 2) {
            return RefitStatus.REFITTED;
        }
        double threshold = Math.max(1.05, maxDegradationRatio);
        return sahDegradationRatio() > threshold
                ? RefitStatus.REBUILD_SAH_DEGRADED
                : RefitStatus.REFITTED;
    }

    private double computeSahCost() {
        if (nodeCount == 0) {
            return 0.0;
        }
        double rootArea = nodeSurfaceArea(0);
        if (rootArea <= 1.0E-9) {
            return nodeCount;
        }
        double total = 0.0;
        for (int i = 0; i < nodeCount; i++) {
            double area = nodeSurfaceArea(i);
            total += (leftChild[i] == EMPTY_NODE ? 1.0 : 0.5) * (area / rootArea);
        }
        return total;
    }

    private double nodeSurfaceArea(int node) {
        double dx = Math.max(0.0, maxX[node] - minX[node]);
        double dy = Math.max(0.0, maxY[node] - minY[node]);
        double dz = Math.max(0.0, maxZ[node] - minZ[node]);
        return 2.0 * (dx * dy + dy * dz + dz * dx);
    }

    public void queryAabb(AABB query, IntConsumer partIndexConsumer) {
        if (nodeCount == 0) {
            return;
        }
        int[] stack = new int[Math.max(16, Math.min(nodeCount, 256))];
        int top = 0;
        stack[top++] = 0;
        while (top > 0) {
            int node = stack[--top];
            if (!overlapsNode(node, query.minX, query.minY, query.minZ, query.maxX, query.maxY, query.maxZ)) {
                continue;
            }
            int left = leftChild[node];
            if (left == EMPTY_NODE) {
                partIndexConsumer.accept(leafPartIndex[node]);
            } else {
                if (top + 2 > stack.length) {
                    stack = java.util.Arrays.copyOf(stack, stack.length * 2);
                }
                stack[top++] = rightChild[node];
                stack[top++] = left;
            }
        }
    }

    public void querySegment(Vec3 from, Vec3 to, IntConsumer partIndexConsumer) {
        if (nodeCount == 0) {
            return;
        }
        int[] stack = new int[Math.max(16, Math.min(nodeCount, 256))];
        int top = 0;
        stack[top++] = 0;
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        while (top > 0) {
            int node = stack[--top];
            if (!segmentIntersectsNode(node, from.x, from.y, from.z, dx, dy, dz)) {
                continue;
            }
            int left = leftChild[node];
            if (left == EMPTY_NODE) {
                partIndexConsumer.accept(leafPartIndex[node]);
            } else {
                if (top + 2 > stack.length) {
                    stack = java.util.Arrays.copyOf(stack, stack.length * 2);
                }
                stack[top++] = rightChild[node];
                stack[top++] = left;
            }
        }
    }

    public void queryOverlap(ObbBvhTree other, BiConsumer<Integer, Integer> pairConsumer) {
        Objects.requireNonNull(other, "other");
        Objects.requireNonNull(pairConsumer, "pairConsumer");
        if (nodeCount == 0 || other.nodeCount == 0) {
            return;
        }
        int[] stackA = new int[64];
        int[] stackB = new int[64];
        int top = 0;
        stackA[top] = 0;
        stackB[top] = 0;
        top++;
        while (top > 0) {
            top--;
            int a = stackA[top];
            int b = stackB[top];
            if (!nodesOverlap(this, a, other, b)) {
                continue;
            }
            boolean leafA = leftChild[a] == EMPTY_NODE;
            boolean leafB = other.leftChild[b] == EMPTY_NODE;
            if (leafA && leafB) {
                pairConsumer.accept(leafPartIndex[a], other.leafPartIndex[b]);
                continue;
            }
            if (top + 2 > stackA.length) {
                int next = stackA.length * 2;
                stackA = java.util.Arrays.copyOf(stackA, next);
                stackB = java.util.Arrays.copyOf(stackB, next);
            }
            if (leafB || (!leafA && nodeVolume(this, a) >= nodeVolume(other, b))) {
                stackA[top] = rightChild[a];
                stackB[top] = b;
                top++;
                stackA[top] = leftChild[a];
                stackB[top] = b;
                top++;
            } else {
                stackA[top] = a;
                stackB[top] = other.rightChild[b];
                top++;
                stackA[top] = a;
                stackB[top] = other.leftChild[b];
                top++;
            }
        }
    }

    private boolean overlapsNode(int node, double qMinX, double qMinY, double qMinZ,
                                 double qMaxX, double qMaxY, double qMaxZ) {
        return maxX[node] >= qMinX && minX[node] <= qMaxX
                && maxY[node] >= qMinY && minY[node] <= qMaxY
                && maxZ[node] >= qMinZ && minZ[node] <= qMaxZ;
    }

    private boolean segmentIntersectsNode(int node, double ox, double oy, double oz,
                                          double dx, double dy, double dz) {
        double tMin = 0.0;
        double tMax = 1.0;
        if (Math.abs(dx) < 1.0E-12) {
            if (ox < minX[node] || ox > maxX[node]) {
                return false;
            }
        } else {
            double inv = 1.0 / dx;
            double t1 = (minX[node] - ox) * inv;
            double t2 = (maxX[node] - ox) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return false;
            }
        }
        if (Math.abs(dy) < 1.0E-12) {
            if (oy < minY[node] || oy > maxY[node]) {
                return false;
            }
        } else {
            double inv = 1.0 / dy;
            double t1 = (minY[node] - oy) * inv;
            double t2 = (maxY[node] - oy) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return false;
            }
        }
        if (Math.abs(dz) < 1.0E-12) {
            return oz >= minZ[node] && oz <= maxZ[node];
        }
        double inv = 1.0 / dz;
        double t1 = (minZ[node] - oz) * inv;
        double t2 = (maxZ[node] - oz) * inv;
        if (t1 > t2) {
            double tmp = t1;
            t1 = t2;
            t2 = tmp;
        }
        tMin = Math.max(tMin, t1);
        tMax = Math.min(tMax, t2);
        return tMin <= tMax;
    }

    private static boolean nodesOverlap(ObbBvhTree aTree, int a, ObbBvhTree bTree, int b) {
        return aTree.maxX[a] >= bTree.minX[b] && aTree.minX[a] <= bTree.maxX[b]
                && aTree.maxY[a] >= bTree.minY[b] && aTree.minY[a] <= bTree.maxY[b]
                && aTree.maxZ[a] >= bTree.minZ[b] && aTree.minZ[a] <= bTree.maxZ[b];
    }

    private static double nodeVolume(ObbBvhTree tree, int node) {
        double sx = Math.max(0.0, tree.maxX[node] - tree.minX[node]);
        double sy = Math.max(0.0, tree.maxY[node] - tree.minY[node]);
        double sz = Math.max(0.0, tree.maxZ[node] - tree.minZ[node]);
        return sx * sy * sz;
    }

    private static final class Builder {
        private final AABB[] boxes;
        private final double[] cx;
        private final double[] cy;
        private final double[] cz;
        private final int[] indices;
        private final double[] minX;
        private final double[] minY;
        private final double[] minZ;
        private final double[] maxX;
        private final double[] maxY;
        private final double[] maxZ;
        private final int[] leftChild;
        private final int[] rightChild;
        private final int[] leafPartIndex;
        private final int[] leafNodeForPart;
        private int nextNode = 0;

        Builder(int maxNodes, int leafCount, AABB[] boxes, double[] cx, double[] cy, double[] cz, int[] indices) {
            this.boxes = boxes;
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
            this.indices = indices;
            this.minX = new double[maxNodes];
            this.minY = new double[maxNodes];
            this.minZ = new double[maxNodes];
            this.maxX = new double[maxNodes];
            this.maxY = new double[maxNodes];
            this.maxZ = new double[maxNodes];
            this.leftChild = new int[maxNodes];
            this.rightChild = new int[maxNodes];
            this.leafPartIndex = new int[maxNodes];
            this.leafNodeForPart = new int[leafCount];
        }

        int buildNode(int start, int end) {
            int node = nextNode++;
            double bMinX = Double.POSITIVE_INFINITY;
            double bMinY = Double.POSITIVE_INFINITY;
            double bMinZ = Double.POSITIVE_INFINITY;
            double bMaxX = Double.NEGATIVE_INFINITY;
            double bMaxY = Double.NEGATIVE_INFINITY;
            double bMaxZ = Double.NEGATIVE_INFINITY;
            for (int i = start; i < end; i++) {
                AABB box = boxes[indices[i]];
                if (box.minX < bMinX) bMinX = box.minX;
                if (box.minY < bMinY) bMinY = box.minY;
                if (box.minZ < bMinZ) bMinZ = box.minZ;
                if (box.maxX > bMaxX) bMaxX = box.maxX;
                if (box.maxY > bMaxY) bMaxY = box.maxY;
                if (box.maxZ > bMaxZ) bMaxZ = box.maxZ;
            }
            minX[node] = bMinX;
            minY[node] = bMinY;
            minZ[node] = bMinZ;
            maxX[node] = bMaxX;
            maxY[node] = bMaxY;
            maxZ[node] = bMaxZ;

            int count = end - start;
            if (count == 1) {
                int part = indices[start];
                leftChild[node] = EMPTY_NODE;
                rightChild[node] = EMPTY_NODE;
                leafPartIndex[node] = part;
                leafNodeForPart[part] = node;
                return node;
            }

            double cMinX = Double.POSITIVE_INFINITY, cMaxX = Double.NEGATIVE_INFINITY;
            double cMinY = Double.POSITIVE_INFINITY, cMaxY = Double.NEGATIVE_INFINITY;
            double cMinZ = Double.POSITIVE_INFINITY, cMaxZ = Double.NEGATIVE_INFINITY;
            for (int i = start; i < end; i++) {
                int idx = indices[i];
                if (cx[idx] < cMinX) cMinX = cx[idx];
                if (cx[idx] > cMaxX) cMaxX = cx[idx];
                if (cy[idx] < cMinY) cMinY = cy[idx];
                if (cy[idx] > cMaxY) cMaxY = cy[idx];
                if (cz[idx] < cMinZ) cMinZ = cz[idx];
                if (cz[idx] > cMaxZ) cMaxZ = cz[idx];
            }
            double spanX = cMaxX - cMinX;
            double spanY = cMaxY - cMinY;
            double spanZ = cMaxZ - cMinZ;
            double[] axisCoords = (spanX >= spanY && spanX >= spanZ) ? cx : (spanY >= spanZ ? cy : cz);
            double splitValue = (axisCoords == cx) ? (cMinX + cMaxX) * 0.5
                    : (axisCoords == cy ? (cMinY + cMaxY) * 0.5 : (cMinZ + cMaxZ) * 0.5);

            int mid = partition(start, end, axisCoords, splitValue);
            if (mid == start || mid == end) {
                mid = start + (count >> 1);
            }
            leafPartIndex[node] = EMPTY_NODE;
            leftChild[node] = buildNode(start, mid);
            rightChild[node] = buildNode(mid, end);
            return node;
        }

        private int partition(int start, int end, double[] axis, double pivot) {
            int i = start;
            int j = end - 1;
            while (i <= j) {
                while (i <= j && axis[indices[i]] < pivot) {
                    i++;
                }
                while (i <= j && axis[indices[j]] >= pivot) {
                    j--;
                }
                if (i < j) {
                    int tmp = indices[i];
                    indices[i] = indices[j];
                    indices[j] = tmp;
                    i++;
                    j--;
                }
            }
            return i;
        }

        ObbBvhTree finish() {
            return new ObbBvhTree(leafNodeForPart.length, nextNode, minX, minY, minZ, maxX, maxY, maxZ,
                    leftChild, rightChild, leafPartIndex, leafNodeForPart);
        }
    }
}
