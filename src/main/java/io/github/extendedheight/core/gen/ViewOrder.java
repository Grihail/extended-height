package io.github.extendedheight.core.gen;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraftforge.common.util.ChunkCoordComparator;

import io.github.extendedheight.core.IViewPlayer;

/** Порядок чанков по взгляду игрока (только расширенные миры): впереди раньше, сбоку позже, сзади ещё позже */
public final class ViewOrder {

    /** Чанк прямо сзади считается дальше в 1 + BACK_WEIGHT раз, сбоку — в 1 + BACK_WEIGHT / 2 */
    static final double BACK_WEIGHT = 2.0;
    /** Ближе этого (в чанках) — только по расстоянию: чанки под ногами нужны всегда */
    static final double NEAR = 1.5;
    /** Скорость (блоков за тик), с которой движение весит половину взгляда */
    private static final double FULL_SPEED = 0.5;

    private ViewOrder() {}

    /** Направление по горизонтали с весом до 1: взгляд (слабее при взгляде вверх и вниз) плюс движение */
    public static double[] direction(EntityPlayer p, double velX, double velZ) {
        double yaw = Math.toRadians(p.rotationYaw), pitch = Math.toRadians(p.rotationPitch);
        double h = Math.cos(pitch);
        double dx = -Math.sin(yaw) * h, dz = Math.cos(yaw) * h;
        double speed = Math.sqrt(velX * velX + velZ * velZ);
        if (speed > 0.02) {
            // Чанки по ходу понадобятся скоро, даже если игрок смотрит в сторону
            double wv = 0.5 * Math.min(1, speed / FULL_SPEED) / speed;
            dx += velX * wv;
            dz += velZ * wv;
        }
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len > 1) {
            dx /= len;
            dz /= len;
        }
        return new double[] { dx, dz };
    }

    /** Направление игрока сервера: скорость считает миксин EntityPlayerMP */
    public static double[] direction(EntityPlayer p) {
        if (p instanceof IViewPlayer) {
            double[] v = ((IViewPlayer) p).eh$velocity();
            return direction(p, v[0], v[1]);
        }
        return direction(p, 0, 0);
    }

    /** Взвешенное расстояние в чанках от точки (px, pz) в блоках до центра чанка; dir — из direction */
    public static double score(double px, double pz, double dirX, double dirZ, int cx, int cz) {
        double vx = (cx << 4) + 8 - px, vz = (cz << 4) + 8 - pz;
        double dist = Math.sqrt(vx * vx + vz * vz);
        double d = dist / 16;
        if (d < NEAR) {
            return d;
        }
        double c = (vx * dirX + vz * dirZ) / dist;
        return d * (1 + BACK_WEIGHT * (1 - c) * 0.5);
    }

    /** Кубы (C3): взвешенное расстояние в кубах от точки (блоки) до центра куба; dir — единичный 3D или нулевой */
    public static double score3d(double px, double py, double pz, double dirX, double dirY, double dirZ, int cx, int cy,
        int cz) {
        double vx = (cx << 4) + 8 - px, vy = (cy << 4) + 8 - py, vz = (cz << 4) + 8 - pz;
        double dist = Math.sqrt(vx * vx + vy * vy + vz * vz);
        double d = dist / 16;
        if (d < NEAR) {
            return d;
        }
        double c = (vx * dirX + vy * dirY + vz * dirZ) / dist;
        return d * (1 + BACK_WEIGHT * (1 - c) * 0.5);
    }

    /** Кубы: направление взгляда в 3D (вверх и вниз тоже) плюс движение; длина до 1 */
    public static double[] direction3d(EntityPlayer p, double velX, double velY, double velZ) {
        double yaw = Math.toRadians(p.rotationYaw), pitch = Math.toRadians(p.rotationPitch);
        double h = Math.cos(pitch);
        return blend(-Math.sin(yaw) * h, -Math.sin(pitch), Math.cos(yaw) * h, velX, velY, velZ);
    }

    /** Взгляд плюс движение с весом по скорости (блоков за тик) */
    public static double[] blend(double dx, double dy, double dz, double velX, double velY, double velZ) {
        double speed = Math.sqrt(velX * velX + velY * velY + velZ * velZ);
        if (speed > 0.02) {
            double wv = 0.5 * Math.min(1, speed / FULL_SPEED) / speed;
            dx += velX * wv;
            dy += velY * wv;
            dz += velZ * wv;
        }
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len > 1) {
            dx /= len;
            dy /= len;
            dz /= len;
        }
        return new double[] { dx, dy, dz };
    }

    /** Сравнение чанков для игрока: по взвешенному расстоянию, при равенстве — по x, затем по z */
    public static final class ChunkComparator extends ChunkCoordComparator {

        private final double px, pz, dx, dz;

        public ChunkComparator(EntityPlayerMP player) {
            super(player);
            px = player.posX;
            pz = player.posZ;
            double[] d = direction(player);
            dx = d[0];
            dz = d[1];
        }

        @Override
        public int compare(ChunkCoordIntPair a, ChunkCoordIntPair b) {
            int c = Double.compare(
                score(px, pz, dx, dz, a.chunkXPos, a.chunkZPos),
                score(px, pz, dx, dz, b.chunkXPos, b.chunkZPos));
            if (c != 0) {
                return c;
            }
            return a.chunkXPos != b.chunkXPos ? Integer.compare(a.chunkXPos, b.chunkXPos)
                : Integer.compare(a.chunkZPos, b.chunkZPos);
        }
    }

}
