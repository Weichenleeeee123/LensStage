"""Generate soft 360-degree equirectangular VR atmosphere skydomes (2048x1024) for LensStage."""
from pathlib import Path
import numpy as np
from PIL import Image, ImageFilter

OUT = Path(__file__).resolve().parents[1] / "app/src/main/assets/sky"
W, H = 2048, 1024


def make_grid():
    u = (np.arange(W, dtype=np.float32) + 0.5) / W
    v = (np.arange(H, dtype=np.float32) + 0.5) / H
    theta = np.broadcast_to((u * (2.0 * np.pi))[None, :], (H, W))
    phi = np.broadcast_to(((0.5 - v) * np.pi)[:, None], (H, W))  # +pi/2 zenith, 0 horizon, -pi/2 nadir
    return theta, phi


def seamless_blur(arr: np.ndarray, radius: float) -> np.ndarray:
    img = Image.fromarray(np.clip(arr * 255.0, 0, 255).astype(np.uint8), mode="RGB")
    tiled = Image.new("RGB", (W * 3, H))
    tiled.paste(img, (0, 0))
    tiled.paste(img, (W, 0))
    tiled.paste(img, (W * 2, 0))
    blurred = tiled.filter(ImageFilter.GaussianBlur(radius=radius)).crop((W, 0, W * 2, H))
    return np.asarray(blurred, dtype=np.float32) / 255.0


def add_bokeh(
    canvas: np.ndarray,
    theta: np.ndarray,
    phi: np.ndarray,
    rng: np.random.Generator,
    count: int,
    palette: list[tuple[float, float, float]],
    phi_range: tuple[float, float],
    rad_range: tuple[float, float],
    strength: float,
):
    for _ in range(count):
        t0 = rng.uniform(0.0, 2.0 * np.pi)
        p0 = rng.uniform(phi_range[0], phi_range[1])
        rad = rng.uniform(rad_range[0], rad_range[1])
        col = np.array(palette[int(rng.integers(0, len(palette)))], dtype=np.float32)
        dt = np.angle(np.exp(1j * (theta - t0)))
        dp = phi - p0
        dist = np.sqrt((dt * np.cos(p0)) ** 2 + dp ** 2)
        # Soft bokeh disc with subtle brighter outer halo + Gaussian falloff
        core = np.clip(1.0 - (dist / rad) ** 2, 0.0, 1.0) ** 1.4
        glow = np.exp(-(dist ** 2) / (2.0 * (rad * 1.15) ** 2))
        disc = (0.45 * core + 0.55 * glow) * rng.uniform(0.4, 1.0) * strength
        canvas += disc[:, :, None] * col[None, None, :]


def generate_skyline(
    rng: np.random.Generator,
    num_towers: int,
    min_h: float,
    max_h: float,
    theta_bins: int = W,
) -> np.ndarray:
    heights = np.zeros(theta_bins, dtype=np.float32)
    for _ in range(num_towers):
        c = int(rng.integers(0, theta_bins))
        half_w = int(rng.integers(max(6, theta_bins // 160), max(14, theta_bins // 42)))
        h = rng.uniform(min_h, max_h)
        idx = (np.arange(c - half_w, c + half_w + 1)) % theta_bins
        heights[idx] = np.maximum(heights[idx], h)
    return heights


def add_neon_signs(
    canvas: np.ndarray,
    theta: np.ndarray,
    phi: np.ndarray,
    rng: np.random.Generator,
    count: int,
    palette: list[tuple[float, float, float]],
    max_phi: float,
    strength: float,
):
    for _ in range(count):
        t0 = rng.uniform(0.0, 2.0 * np.pi)
        p0 = rng.uniform(0.008, max_phi)
        half_w = rng.uniform(0.004, 0.014)
        half_h = rng.uniform(0.012, 0.040)
        col = np.array(palette[int(rng.integers(0, len(palette)))], dtype=np.float32)
        dt = np.angle(np.exp(1j * (theta - t0)))
        dp = phi - p0
        mask = np.exp(-((dt / half_w) ** 2 + (dp / half_h) ** 2) * 1.6)
        canvas += (mask * rng.uniform(0.5, 1.0) * strength)[:, :, None] * col[None, None, :]


def generate_rain() -> np.ndarray:
    rng = np.random.default_rng(202604)
    theta, phi = make_grid()
    t_up = np.clip(phi / (0.5 * np.pi), 0.0, 1.0)
    t_down = np.clip(-phi / (0.5 * np.pi), 0.0, 1.0)

    zenith = np.array([0.028, 0.048, 0.088], dtype=np.float32)
    horizon = np.array([0.085, 0.155, 0.235], dtype=np.float32)
    nadir = np.array([0.022, 0.032, 0.052], dtype=np.float32)

    sky = np.where(
        phi[:, :, None] >= 0,
        horizon * (1.0 - t_up[:, :, None] ** 0.60) + zenith * (t_up[:, :, None] ** 0.60),
        horizon * (1.0 - t_down[:, :, None] ** 0.72) + nadir * (t_down[:, :, None] ** 0.72),
    )

    # Diagonal rain-mist layers near the horizon
    mist = (
        0.022 * (0.5 + 0.5 * np.sin(theta * 4.0 + phi * 18.0))
        + 0.012 * (0.5 + 0.5 * np.cos(theta * 9.0 - phi * 26.0))
    ) * np.exp(-(phi * 4.2) ** 2)
    sky += mist[:, :, None] * np.array([0.35, 0.65, 0.92], dtype=np.float32)

    # Two depth tiers of cyber-noir skyscraper silhouettes
    far_h = generate_skyline(rng, num_towers=78, min_h=0.06, max_h=0.28)[None, :]
    far_mask = np.clip((far_h - phi) * 85.0, 0.0, 1.0) * np.clip((phi + 0.06) * 30.0, 0.0, 1.0)
    sky = sky * (1.0 - 0.65 * far_mask[:, :, None]) + np.array([0.036, 0.058, 0.095], dtype=np.float32) * (0.65 * far_mask[:, :, None])

    near_h = generate_skyline(rng, num_towers=52, min_h=0.04, max_h=0.20)[None, :]
    near_mask = np.clip((near_h - phi) * 110.0, 0.0, 1.0) * np.clip((phi + 0.06) * 28.0, 0.0, 1.0)
    sky = sky * (1.0 - 0.78 * near_mask[:, :, None]) + np.array([0.014, 0.022, 0.040], dtype=np.float32) * (0.78 * near_mask[:, :, None])

    # Vertical skyscraper window/sign clusters + soft rain-night bokeh
    add_neon_signs(
        sky, theta, phi, rng, count=64,
        palette=[(0.25, 0.72, 0.92), (0.94, 0.58, 0.24), (0.35, 0.82, 0.88)],
        max_phi=0.18, strength=0.22,
    )
    add_bokeh(
        sky, theta, phi, rng, count=58,
        palette=[(0.22, 0.68, 0.95), (0.92, 0.56, 0.22), (0.34, 0.80, 0.88)],
        phi_range=(-0.03, 0.19), rad_range=(0.015, 0.058), strength=0.20,
    )
    return seamless_blur(sky, radius=6.5)


def generate_neon() -> np.ndarray:
    rng = np.random.default_rng(202605)
    theta, phi = make_grid()
    t_up = np.clip(phi / (0.5 * np.pi), 0.0, 1.0)
    t_down = np.clip(-phi / (0.5 * np.pi), 0.0, 1.0)

    zenith = np.array([0.048, 0.024, 0.042], dtype=np.float32)
    horizon = np.array([0.175, 0.082, 0.072], dtype=np.float32)
    nadir = np.array([0.032, 0.022, 0.028], dtype=np.float32)

    sky = np.where(
        phi[:, :, None] >= 0,
        horizon * (1.0 - t_up[:, :, None] ** 0.62) + zenith * (t_up[:, :, None] ** 0.62),
        horizon * (1.0 - t_down[:, :, None] ** 0.72) + nadir * (t_down[:, :, None] ** 0.72),
    )

    jade_wash = (0.5 + 0.5 * np.cos(theta - 1.15)) * np.exp(-(phi * 4.0) ** 2)
    crimson_wash = (0.5 + 0.5 * np.cos(theta + 1.85)) * np.exp(-(phi * 4.0) ** 2)
    sky += jade_wash[:, :, None] * np.array([0.032, 0.105, 0.078], dtype=np.float32)
    sky += crimson_wash[:, :, None] * np.array([0.115, 0.036, 0.030], dtype=np.float32)

    # Dense 1990s Hong Kong streetscape tenement blocks
    block_h = generate_skyline(rng, num_towers=88, min_h=0.05, max_h=0.24)[None, :]
    block_mask = np.clip((block_h - phi) * 95.0, 0.0, 1.0) * np.clip((phi + 0.05) * 28.0, 0.0, 1.0)
    sky = sky * (1.0 - 0.72 * block_mask[:, :, None]) + np.array([0.032, 0.015, 0.020], dtype=np.float32) * (0.72 * block_mask[:, :, None])

    # Vertical glowing neon signs & warm emerald/crimson bokeh
    add_neon_signs(
        sky, theta, phi, rng, count=76,
        palette=[(0.96, 0.44, 0.18), (0.95, 0.24, 0.28), (0.20, 0.84, 0.60), (0.98, 0.76, 0.30)],
        max_phi=0.20, strength=0.26,
    )
    add_bokeh(
        sky, theta, phi, rng, count=58,
        palette=[(0.96, 0.46, 0.22), (0.92, 0.24, 0.28), (0.20, 0.80, 0.60)],
        phi_range=(-0.035, 0.19), rad_range=(0.016, 0.060), strength=0.22,
    )
    return seamless_blur(sky, radius=7.0)


def generate_sun() -> np.ndarray:
    theta, phi = make_grid()
    t_up = np.clip(phi / (0.5 * np.pi), 0.0, 1.0)
    t_down = np.clip(-phi / (0.5 * np.pi), 0.0, 1.0)

    # Gentle pastoral luminance ceiling (~0.48) preserves high contrast for foreground white maquettes.
    zenith = np.array([0.14, 0.24, 0.38], dtype=np.float32)
    horizon = np.array([0.41, 0.33, 0.24], dtype=np.float32)
    nadir = np.array([0.12, 0.11, 0.10], dtype=np.float32)

    sky = np.where(
        phi[:, :, None] >= 0,
        horizon * (1.0 - t_up[:, :, None] ** 0.64) + zenith * (t_up[:, :, None] ** 0.64),
        horizon * (1.0 - t_down[:, :, None] ** 0.75) + nadir * (t_down[:, :, None] ** 0.75),
    )

    # Directional golden-hour sun disc halo
    sun_dt = np.angle(np.exp(1j * (theta - 0.62)))
    sun_dp = phi - 0.21
    sun_glow = np.exp(-(sun_dt ** 2 + sun_dp ** 2) / 0.26)
    sky += sun_glow[:, :, None] * np.array([0.19, 0.14, 0.06], dtype=np.float32)

    # Sunlit pastoral cloud sea bands
    cloud_wave = 0.5 + 0.5 * np.sin(theta * 3.0 + np.cos(theta * 2.0) * 0.8) * np.cos(phi * 11.0 - 1.1)
    cloud_wave2 = 0.5 + 0.5 * np.cos(theta * 5.0 - np.sin(theta * 3.0) * 0.6) * np.sin(phi * 15.0 + 0.5)
    cloud_mask = np.clip(0.65 * cloud_wave + 0.35 * cloud_wave2 - 0.44, 0.0, 1.0) * np.exp(-((phi - 0.26) * 3.1) ** 2)
    sky += cloud_mask[:, :, None] * np.array([0.14, 0.12, 0.09], dtype=np.float32)

    # Three-layer atmospheric-perspective mountain silhouettes along the horizon
    layers = [
        (0.115, 0.055 * np.sin(theta * 2.0 + 0.3) + 0.032 * np.cos(theta * 5.0 - 0.4), [0.22, 0.23, 0.27], 0.48),
        (0.075, 0.042 * np.sin(theta * 3.0 + 1.4) + 0.024 * np.cos(theta * 7.0 + 0.2), [0.18, 0.19, 0.22], 0.62),
        (0.038, 0.028 * np.cos(theta * 4.0 - 0.7) + 0.018 * np.sin(theta * 9.0 - 1.1), [0.14, 0.14, 0.15], 0.74),
    ]
    for base_h, mod, col, blend in layers:
        ridge = base_h + mod
        mask = np.clip((ridge - phi) * 55.0, 0.0, 1.0) * np.clip((phi + 0.07) * 20.0, 0.0, 1.0)
        sky = sky * (1.0 - blend * mask[:, :, None]) + np.array(col, dtype=np.float32) * (blend * mask[:, :, None])

    return seamless_blur(sky, radius=6.5)


def save_jpg(path: Path, arr: np.ndarray):
    img = Image.fromarray(np.clip(arr * 255.0, 0, 255).astype(np.uint8), mode="RGB")
    img.save(path, format="JPEG", quality=92, optimize=True)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    save_jpg(OUT / "rain.jpg", generate_rain())
    save_jpg(OUT / "neon.jpg", generate_neon())
    save_jpg(OUT / "sun.jpg", generate_sun())
    print(f"Generated 3 skydomes (2048x1024) in {OUT}")


if __name__ == "__main__":
    main()
