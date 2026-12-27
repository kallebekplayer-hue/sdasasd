package dev.cortelab.physics;

/** Quaternion unitário de orientação. */
public record Quat(double x, double y, double z, double w) {
    public static final Quat IDENTITY = new Quat(0, 0, 0, 1);

    public static Quat aroundY(double radians) {
        return new Quat(0, Math.sin(radians / 2), 0, Math.cos(radians / 2));
    }
    /** Quaternion cuja rotação leva os eixos do mundo aos eixos ortonormais dados. */
    public static Quat fromBasis(Vec a, Vec b, Vec c) {
        double m00 = a.x(), m10 = a.y(), m20 = a.z(), m01 = b.x(), m11 = b.y(), m21 = b.z(),
                m02 = c.x(), m12 = c.y(), m22 = c.z(), t = m00 + m11 + m22;
        if (t > 0) {
            double s = Math.sqrt(t + 1) * 2;
            return new Quat((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, s / 4).normalized();
        } else if (m00 > m11 && m00 > m22) {
            double s = Math.sqrt(1 + m00 - m11 - m22) * 2;
            return new Quat(s / 4, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s).normalized();
        } else if (m11 > m22) {
            double s = Math.sqrt(1 + m11 - m00 - m22) * 2;
            return new Quat((m01 + m10) / s, s / 4, (m12 + m21) / s, (m02 - m20) / s).normalized();
        }
        double s = Math.sqrt(1 + m22 - m00 - m11) * 2;
        return new Quat((m02 + m20) / s, (m12 + m21) / s, s / 4, (m10 - m01) / s).normalized();
    }
    public Quat conjugate() { return new Quat(-x, -y, -z, w); }
    public Quat mul(Quat o) {
        return new Quat(
                w * o.x + x * o.w + y * o.z - z * o.y,
                w * o.y - x * o.z + y * o.w + z * o.x,
                w * o.z + x * o.y - y * o.x + z * o.w,
                w * o.w - x * o.x - y * o.y - z * o.z);
    }
    public Quat normalized() {
        double l = Math.sqrt(x * x + y * y + z * z + w * w);
        return l < 1e-12 ? IDENTITY : new Quat(x / l, y / l, z / l, w / l);
    }
    public Vec rotate(Vec v) {
        Vec u = new Vec(x, y, z);
        Vec t = u.cross(v).mul(2);
        return v.add(t.mul(w)).add(u.cross(t));
    }
    /** Aplica um pequeno vetor de rotação (eixo * ângulo), em coordenadas do mundo. */
    public Quat integrate(Vec r) {
        Quat d = new Quat(r.x(), r.y(), r.z(), 0).mul(this);
        return new Quat(x + d.x / 2, y + d.y / 2, z + d.z / 2, w + d.w / 2).normalized();
    }
    public static Quat nlerp(Quat a, Quat b, double t) {
        double s = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w < 0 ? -1 : 1;
        return new Quat(a.x + (s * b.x - a.x) * t, a.y + (s * b.y - a.y) * t,
                a.z + (s * b.z - a.z) * t, a.w + (s * b.w - a.w) * t).normalized();
    }
}
