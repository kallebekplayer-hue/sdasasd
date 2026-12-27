package dev.cortelab.physics;

/** Caixa alinhada aos eixos (colisão de blocos e jogadores). */
public record Box(Vec min, Vec max) {
    public boolean contains(Vec p) {
        return p.x() > min.x() && p.x() < max.x() && p.y() > min.y() && p.y() < max.y()
                && p.z() > min.z() && p.z() < max.z();
    }
    public boolean intersects(Box o) {
        return min.x() < o.max.x() && max.x() > o.min.x() && min.y() < o.max.y() && max.y() > o.min.y()
                && min.z() < o.max.z() && max.z() > o.min.z();
    }
}
