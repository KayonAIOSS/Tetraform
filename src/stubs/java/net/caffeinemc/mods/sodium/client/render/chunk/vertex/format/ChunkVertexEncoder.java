// Compile-time outline of a class from Sodium; the real one is there when that mod is installed.
package net.caffeinemc.mods.sodium.client.render.chunk.vertex.format;
public interface ChunkVertexEncoder {
    class Vertex {
        public float x, y, z;
        public int color;
        public float ao;
        public float u, v;
        public int light;
    }
}
