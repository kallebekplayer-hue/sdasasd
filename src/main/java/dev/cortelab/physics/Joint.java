package dev.cortelab.physics;

/** Articulação esférica; rest é a rotação relativa original entre os corpos. */
public record Joint(Body a, Body b, Vec anchorA, Vec anchorB, Quat rest, double limit, double stiffness) {

    public static Joint at(Body a, Body b, Vec world, double limit) {
        return new Joint(a, b, a.toLocal(world), b.toLocal(world), a.q.conjugate().mul(b.q), limit, 1);
    }

    void solve(double h) {
        Quat e = b.q.mul(a.q.mul(rest).conjugate());
        if (e.w() < 0) e = new Quat(-e.x(), -e.y(), -e.z(), -e.w());
        Vec axis = new Vec(e.x(), e.y(), e.z());
        double sin = axis.length();
        if (sin > 1e-9) {
            double angle = 2 * Math.atan2(sin, e.w());
            double fix = Math.max(0, angle - limit) + Math.min(angle, limit) * Math.min(1, stiffness * h);
            Vec n = axis.mul(1 / sin);
            double wa = n.dot(a.invInertiaWorld(n)), wb = n.dot(b.invInertiaWorld(n));
            Vec p = n.mul(fix / (wa + wb));
            a.q = a.q.integrate(a.invInertiaWorld(p));
            b.q = b.q.integrate(b.invInertiaWorld(p).mul(-1));
        }
        Vec ra = a.q.rotate(anchorA), rb = b.q.rotate(anchorB);
        Vec d = b.x.add(rb).sub(a.x.add(ra));
        double c = d.length();
        if (c < 1e-9) return;
        Vec n = d.mul(1 / c);
        Vec p = n.mul(c / (a.weight(ra, n) + b.weight(rb, n)));
        a.correct(ra, p);
        b.correct(rb, p.mul(-1));
    }

    public double error() { return a.toWorld(anchorA).sub(b.toWorld(anchorB)).length(); }

    boolean connects(Body p, Body o) { return (p == a && o == b) || (p == b && o == a); }
}
