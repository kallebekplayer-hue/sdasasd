package dev.cortelab.physics;

/** Vetor imutável. Sem dependências do Minecraft. */
public record Vec(double x, double y, double z) {
    public static final Vec ZERO = new Vec(0, 0, 0);
    public Vec add(Vec o) { return new Vec(x + o.x, y + o.y, z + o.z); }
    public Vec sub(Vec o) { return new Vec(x - o.x, y - o.y, z - o.z); }
    public Vec mul(double s) { return new Vec(x * s, y * s, z * s); }
    public double dot(Vec o) { return x * o.x + y * o.y + z * o.z; }
    public Vec cross(Vec o) { return new Vec(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x); }
    public double length() { return Math.sqrt(dot(this)); }
    public Vec normalized() { double l = length(); return l < 1e-12 ? ZERO : mul(1 / l); }
    public double get(int axis) { return axis == 0 ? x : axis == 1 ? y : z; }
    public static Vec axis(int axis, double v) {
        return axis == 0 ? new Vec(v, 0, 0) : axis == 1 ? new Vec(0, v, 0) : new Vec(0, 0, v);
    }
}
