"""Generate soft 360-degree equirectangular VR atmosphere skydomes for LensStage."""
from pathlib import Path
import numpy as np
from PIL import Image, ImageFilter

OUT = Path(__file__).resolve().parents[1] / "app/src/main/assets/sky"
W, H = 1024, 512


def make_grid():
    u = (np.arange(W, dtype=np.float32) + 0.5) / W
    v = (np.arange(H, dtype=np.float32) + 0.5) / H
    theta = np.broadcast_to((u * (2.0 * np.pi))[None, :], (H, W))
    phi = np.broadcast_to(((0.5 - v) * np.pi)[:, None], (H, W))  # +pi/2 zenith, 0 horizon, -pi/2 nadir
    return theta, phi


def seamless_blur(arr: np.ndarray, radius: float) -> np.ndarray:
    img = Image.fromarray(np.clip(arr * 255.0, 0, 255).astype(np.uint8), mode="RGB")
    # Tile horizontally so horizontal wrap stays seamless after Gaussian blur.
    tiled = Image.new("RGB", (W * 3, H))
    tiled.paste(img, (0, 0))
    tiled.paste(img, (W, 0))
    tiled.paste(img, (W * 2, 0))
    blurred = tiled.filter(ImageFilter.GaussianBlur(radius=radius)).crop((W, 0, W * 2, H))
    return np.asarray(blurred, dtype=np.float32) / 255.0


def add_bokeh(canvas: np.ndarray, theta: np.ndarray, phi: np.ndarray, rng: np.random.Generator,
              count: int, palette: list[tuple[float, float, float]], phi_range: tuple[float, float],
              strength: float):
    for _ in range(count):
        t0 = rng.uniform(0.0, 2.0 * np.pi)
        p0 = rng.uniform(phi_range[0], phi_range[1])
        rad = rng.uniform(0.025, 0.095)
        col = np.array(palette[int(rng.integers(0, len(palette)))], dtype=np.float32)
        dt = np.angle(np.exp(1j * (theta - t0)))
        dp = phi - p0
        dist2 = (dt * np.cos(p0)) ** 2 + dp ** 2
        glow = np.exp(-dist2 / (2.0 * rad * rad)) * rng.uniform(0.35, 1.0) * strength
        canvas += glow[:, :, None] * col[None, None, :]


def generate_rain() -> np.ndarray:
    rng = np.random.default_rng(202601)
    theta, phi = make_grid()
    t_up = np.clip(phi / (0.5 * np.pi), 0.0, 1.0)
    t_down = np.clip(-phi / (0.5 * np.pi), 0.0, 1.0)

    zenith = np.array([0.035, 0.055, 0.095], dtype=np.float32)
    horizon = np.array([0.085, 0.145, 0.210], dtype=np.float32)
    nadir = np.array([0.025, 0.035, 0.055], dtype=np.float32)

    sky = np.where(
        phi[:, :, None] >= 0,
        horizon * (1.0 - t_up[:, :, None] ** 0.65) + zenith * (t_up[:, :, None] ** 0.65),
        horizon * (1.0 - t_down[:, :, None] ** 0.7) + nadir * (t_down[:, :, None] ** 0.7),
    )

    # Soft distant skyline silhouette near the horizon
    skyline_h = (
        0.045
        + 0.035 * np.sin(theta * 5.0 + 0.4)
        + 0.025 * np.cos(theta * 13.0 - 1.1)
        + 0.015 * np.sin(theta * 29.0)
    )
    city_mask = np.clip((skyline_h - phi) * 35.0, 0.0, 1.0) * np.clip((phi + 0.06) * 20.0, 0.0, 1.0)
    sky = sky * (1.0 - 0.55 * city_mask[:, :, None]) + np.array([0.02, 0.03, 0.05]) * (0.55 * city_mask[:, :, None])

    # Subtle rain mist bands & distant amber/cyan bokeh
    mist = 0.018 * (0.5 + 0.5 * np.sin(theta * 3.0 + phi * 12.0)) * np.exp(-(phi * 4.5) ** 2)
    sky += mist[:, :, None] * np.array([0.45, 0.70, 0.95], dtype=np.float32)

    add_bokeh(
        sky, theta, phi, rng, count=26,
        palette=[(0.22, 0.58, 0.85), (0.85, 0.52, 0.24), (0.28, 0.72, 0.78)],
        phi_range=(-0.03, 0.14), strength=0.14,
    )
    return seamless_blur(sky, radius=10.0)


def generate_neon() -> np.ndarray:
    rng = np.random.default_rng(202602)
    theta, phi = make_grid()
    t_up = np.clip(phi / (0.5 * np.pi), 0.0, 1.0)
    t_down = np.clip(-phi / (0.5 * np.pi), 0.0, 1.0)

    zenith = np.array([0.055, 0.030, 0.045], dtype=np.float32)
    horizon = np.array([0.165, 0.085, 0.075], dtype=np.float32)
    nadir = np.array([0.035, 0.025, 0.030], dtype=np.float32)

    sky = np.where(
        phi[:, :, None] >= 0,
        horizon * (1.0 - t_up[:, :, None] ** 0.62) + zenith * (t_up[:, :, None] ** 0.62),
        horizon * (1.0 - t_down[:, :, None] ** 0.72) + nadir * (t_down[:, :, None] ** 0.72),
    )

    # Warm amber vs jade neon horizon wash
    jade_side = (0.5 + 0.5 * np.cos(theta - 1.2)) * np.exp(-(phi * 4.2) ** 2)
    crimson_side = (0.5 + 0.5 * np.cos(theta + 1.8)) * np.exp(-(phi * 4.2) ** 2)
    sky += jade_side[:, :, None] * np.array([0.03, 0.095, 0.075], dtype=np.float32)
    sky += crimson_side[:, :, None] * np.array([0.11, 0.035, 0.03], dtype=np.float32)

    add_bokeh(
        sky, theta, phi, rng, count=28,
        palette=[(0.95, 0.45, 0.22), (0.92, 0.24, 0.28), (0.20, 0.76, 0.58)],
        phi_range=(-0.04, 0.16), strength=0.13,
    )
    return seamless_blur(sky, radius=11.0)


def generate_sun() -> np.ndarray:
    rng = np.random.default_rng(202603)
    theta, phi = make_grid()
    t_up = np.clip(phi / (0.5 * np.pi), 0.0, 1.0)
    t_down = np.clip(-phi / (0.5 * np.pi), 0.0, 1.0)

    # Keep luminance gentle (approx 0.16 - 0.44) so foreground white maquettes retain strong contrast.
    zenith = np.array([0.15, 0.23, 0.34], dtype=np.float32)
    horizon = np.array([0.38, 0.31, 0.24], dtype=np.float32)
    nadir = np.array([0.12, 0.11, 0.10], dtype=np.float32)

    sky = np.where(
        phi[:, :, None] >= 0,
        horizon * (1.0 - t_up[:, :, None] ** 0.68) + zenith * (t_up[:, :, None] ** 0.68),
        horizon * (1.0 - t_down[:, :, None] ** 0.75) + nadir * (t_down[:, :, None] ** 0.75),
    )

    # Soft golden-hour directional sun glow + distant rolling hills
    sun_dt = np.angle(np.exp(1j * (theta - 0.65)))
    sun_dp = phi - 0.22
    sun_glow = np.exp(-(sun_dt ** 2 + sun_dp ** 2) / 0.28)
    sky += sun_glow[:, :, None] * np.array([0.18, 0.13, 0.06], dtype=np.float32)

    hills = 0.03 + 0.035 * np.sin(theta * 2.0 + 0.5) + 0.02 * np.cos(theta * 4.0 - 0.8)
    hill_mask = np.clip((hills - phi) * 24.0, 0.0, 1.0) * np.clip((phi + 0.08) * 16.0, 0.0, 1.0)
    sky = sky * (1.0 - 0.38 * hill_mask[:, :, None]) + np.array([0.16, 0.15, 0.14]) * (0.38 * hill_mask[:, :, None])

    # Painterly clouds
    cloud_band = (0.5 + 0.5 * np.sin(theta * 3.0 + np.cos(theta * 2.0)) * np.cos(phi * 9.0 - 1.2))
    cloud_mask = np.clip(cloud_band - 0.45, 0.0, 1.0) * np.exp(-((phi - 0.28) * 3.0) ** 2)
    sky += cloud_mask[:, :, None] * np.array([0.12, 0.10, 0.08], dtype=np.float32)

    return seamless_blur(sky, radius=9.0)


def save_jpg(path: Path, arr: np.ndarray):
    img = Image.fromarray(np.clip(arr * 255.0, 0, 255).astype(np.uint8), mode="RGB")
    img.save(path, format="JPEG", quality=90, optimize=True)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    save_jpg(OUT / "rain.jpg", generate_rain())
    save_jpg(OUT / "neon.jpg", generate_neon())
    save_jpg(OUT / "sun.jpg", generate_sun())
    print(f"Generated 3 skydomes in {OUT}")


if __name__ == "__main__":
    main()
