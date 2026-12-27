package dev.cortelab.physics;

/**
 * Polígono convexo com UV e material. material == null significa cor sólida.
 * solid: faz parte do volume de colisão (false = detalhe visual, como camadas, nariz ou osso).
 */
public record Face(Vec[] p, float[] u, float[] v, Object material, int argb, boolean solid) {

    public static Face flat(int argb, boolean solid, Vec... p) {
        return new Face(p, new float[p.length], new float[p.length], null, argb, solid);
    }

    public Face with(Vec[] points, boolean isSolid) { return new Face(points, u, v, material, argb, isSolid); }

    public Vec normal() {
        Vec n = Vec.ZERO;
        for (int i = 1; i + 1 < p.length; i++) n = n.add(p[i].sub(p[0]).cross(p[i + 1].sub(p[0])));
        return n.normalized();
    }

    public double area() {
        Vec n = Vec.ZERO;
        for (int i = 1; i + 1 < p.length; i++) n = n.add(p[i].sub(p[0]).cross(p[i + 1].sub(p[0])));
        return n.length() / 2;
    }

    /** Mantém o lado sign*(n·p - d) >= 0, interpolando UV. Retorna null se nada sobrar. */
    Face clip(Vec n, double d, int sign, java.util.List<Vec> cut) {
        Vec[] out = new Vec[p.length + 2];
        float[] ou = new float[p.length + 2], ov = new float[p.length + 2];
        int k = 0;
        for (int i = 0; i < p.length; i++) {
            int j = (i + 1) % p.length;
            double a = sign * (n.dot(p[i]) - d), b = sign * (n.dot(p[j]) - d);
            if (a >= 0) { out[k] = p[i]; ou[k] = u[i]; ov[k] = v[i]; k++; }
            if ((a >= 0) != (b >= 0)) {
                double t = a / (a - b);
                Vec x = p[i].add(p[j].sub(p[i]).mul(t));
                out[k] = x;
                ou[k] = (float) (u[i] + (u[j] - u[i]) * t);
                ov[k] = (float) (v[i] + (v[j] - v[i]) * t);
                k++;
                if (cut != null) cut.add(x);
            }
        }
        if (k < 3) return null;
        return new Face(java.util.Arrays.copyOf(out, k), java.util.Arrays.copyOf(ou, k),
                java.util.Arrays.copyOf(ov, k), material, argb, solid);
    }

    /** Caixa de cor sólida (osso, detalhes e o santuário). */
    public static java.util.List<Face> box(Vec c, Vec h, int argb, boolean solid) {
        java.util.List<Face> out = new java.util.ArrayList<>();
        for (int axis = 0; axis < 3; axis++)
            for (int s = -1; s <= 1; s += 2) {
                Vec n = Vec.axis(axis, s * h.get(axis));
                Vec a = Vec.axis((axis + 1) % 3, h.get((axis + 1) % 3));
                Vec b = Vec.axis((axis + 2) % 3, h.get((axis + 2) % 3) * s);
                Vec m = c.add(n);
                out.add(flat(argb, solid, m.sub(a).sub(b), m.add(a).sub(b), m.add(a).add(b), m.sub(a).add(b)));
            }
        return out;
    }
}
