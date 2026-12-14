use super::cache::sha256_hex;
use super::types::NormalizedImageFormat;
use crate::artwork::cache::thumbnail_fallback;
use crate::artwork::decode::{MIN_ARTWORK_SIDE, is_gray_placeholder};
use image::codecs::jpeg::JpegEncoder;
use image::{DynamicImage, GenericImageView, ImageFormat, imageops};
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::Duration;

pub const MAX_IMAGE_BYTES: usize = 8 * 1024 * 1024; // 8 MB limit
pub const MAX_DIMENSION: u32 = 4096;
pub const MIN_DIMENSION: u32 = 10;
pub const TARGET_MAX_SIDE: u32 = 1024;
pub const JPEG_QUALITY: u8 = 92;
pub const NORMALIZED_IMAGE_FORMAT: NormalizedImageFormat = NormalizedImageFormat::Jpeg;

/// Result of downloading, normalizing, and storing artwork locally.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DownloadedArtwork {
    pub local_path: PathBuf,
    pub relative_path: String,
    pub content_hash: String,
    pub bytes: Vec<u8>,
    pub format: NormalizedImageFormat,
}

/// Normalizes image according to specifications:
///
/// - Rejects malformed / out-of-bound dimensions
/// - Center-crops to 1:1 square (matching Discord's square activity artwork card)
/// - Downscales with Lanczos3 if larger than `target_side`
/// - Converts to RGB and encodes as high-quality JPEG
/// - Computes SHA-256 hash of normalized bytes
pub fn normalize_image(img: DynamicImage) -> Result<(Vec<u8>, String), String> {
    normalize_image_with_side(img, TARGET_MAX_SIDE)
}

/// Normalizes image with a configurable target side constraint.
pub fn normalize_image_with_side(
    img: DynamicImage,
    target_side: u32,
) -> Result<(Vec<u8>, String), String> {
    let (bytes, hash, _format) = normalize_image_with_format(img, target_side)?;
    Ok((bytes, hash))
}

/// Normalizes image with a configurable target side constraint and returns the encoded format.
pub fn normalize_image_with_format(
    img: DynamicImage,
    target_side: u32,
) -> Result<(Vec<u8>, String, NormalizedImageFormat), String> {
    let (w, h) = img.dimensions();
    if w < MIN_DIMENSION || h < MIN_DIMENSION {
        return Err(format!("Image dimensions ({w}x{h}) are too small"));
    }
    if w > MAX_DIMENSION || h > MAX_DIMENSION {
        return Err(format!(
            "Image dimensions ({w}x{h}) exceed maximum allowed ({MAX_DIMENSION})"
        ));
    }

    // Center-crop to 1:1 square so Discord's square activity card does not downscale by width
    // and upscale the shorter axis back up.
    let side = w.min(h);
    let square = if w > h {
        let left = (w - h) / 2;
        img.crop_imm(left, 0, side, side)
    } else if h > w {
        let top = (h - w) / 2;
        img.crop_imm(0, top, side, side)
    } else {
        img
    };

    let resized = if side > target_side {
        square.resize_exact(target_side, target_side, imageops::FilterType::Lanczos3)
    } else {
        square
    };

    let rgb = resized.to_rgb8();

    let format = NORMALIZED_IMAGE_FORMAT;
    let mut encoded = Vec::new();
    let mut encoder = JpegEncoder::new_with_quality(&mut encoded, JPEG_QUALITY);
    encoder
        .encode_image(&rgb)
        .map_err(|e| format!("Failed to encode artwork to JPEG: {e}"))?;

    let hash = sha256_hex(&encoded);
    Ok((encoded, hash, format))
}

/// Persistent HTTP downloader with connection pooling for artwork fetching and normalization.
pub struct ArtworkDownloader {
    client: reqwest::blocking::Client,
}

impl ArtworkDownloader {
    /// Initializes an artwork downloader with a pooled HTTP/1.1 client, redirect limit, and timeouts.
    pub fn new() -> Result<Self, reqwest::Error> {
        let client = super::build_http_client(
            Duration::from_secs(8),
            Duration::from_secs(15),
            Some(reqwest::redirect::Policy::limited(5)),
        )?;
        Ok(Self { client })
    }

    /// Download artwork from an HTTPS URL and normalize it to the cache `images/` directory.
    pub fn download_and_normalize(
        &self,
        url: &str,
        images_dir: &Path,
    ) -> Result<DownloadedArtwork, String> {
        self.download_and_normalize_with_limits(url, images_dir, MAX_IMAGE_BYTES, TARGET_MAX_SIDE)
    }

    fn fetch_raw_image(&self, url: &str, max_download_bytes: usize) -> Result<Vec<u8>, String> {
        let response = self
            .client
            .get(url)
            .send()
            .map_err(|e| format!("HTTP request failed: {e}"))?;

        if !response.status().is_success() {
            return Err(format!(
                "HTTP request failed with status: {}",
                response.status()
            ));
        }

        if let Some(content_type) = response.headers().get(reqwest::header::CONTENT_TYPE) {
            let ct = content_type.to_str().unwrap_or_default().to_lowercase();
            if !ct.starts_with("image/")
                && !ct.starts_with("application/octet-stream")
                && !ct.is_empty()
            {
                return Err(format!("Response is not an image (Content-Type: {ct})"));
            }
        }

        let initial_cap = response
            .content_length()
            .map(|len| (len as usize).min(max_download_bytes))
            .unwrap_or(0);
        let mut raw_bytes = Vec::with_capacity(initial_cap);
        let mut buffer = [0u8; 8192];
        let mut reader = response;

        loop {
            let n = reader
                .read(&mut buffer)
                .map_err(|e| format!("Failed reading response stream: {e}"))?;
            if n == 0 {
                break;
            }
            if raw_bytes.len() + n > max_download_bytes {
                return Err(format!(
                    "Artwork download exceeded maximum allowed size ({max_download_bytes} bytes)"
                ));
            }
            raw_bytes.extend_from_slice(&buffer[..n]);
        }

        Ok(raw_bytes)
    }

    fn decode_validated_image(
        raw_bytes: &[u8],
    ) -> Result<(DynamicImage, Option<NormalizedImageFormat>), String> {
        let img_reader = image::ImageReader::new(std::io::Cursor::new(raw_bytes))
            .with_guessed_format()
            .map_err(|e| format!("Failed to guess artwork format: {e}"))?;
        let guessed_format = img_reader.format();
        let decoded = img_reader
            .decode()
            .map_err(|e| format!("Failed to decode artwork image: {e}"))?;

        let (w, h) = decoded.dimensions();
        if w < MIN_ARTWORK_SIDE || h < MIN_ARTWORK_SIDE {
            return Err(format!("Artwork too small ({w}x{h}), likely a placeholder"));
        }
        if is_gray_placeholder(&decoded) {
            return Err("Detected placeholder thumbnail".to_string());
        }

        let passthrough_format = match guessed_format {
            Some(ImageFormat::Jpeg) => Some(NormalizedImageFormat::Jpeg),
            Some(ImageFormat::Png) => Some(NormalizedImageFormat::Png),
            _ => None,
        };

        Ok((decoded, passthrough_format))
    }

    /// Download artwork with configurable download size ceiling and image size.
    pub fn download_and_normalize_with_limits(
        &self,
        url: &str,
        images_dir: &Path,
        max_download_bytes: usize,
        target_side: u32,
    ) -> Result<DownloadedArtwork, String> {
        if !url.starts_with("https://") {
            return Err("Artwork URL must use the HTTPS scheme".to_string());
        }

        let primary_res = self
            .fetch_raw_image(url, max_download_bytes)
            .and_then(|bytes| Self::decode_validated_image(&bytes).map(|decoded| (bytes, decoded)));

        let (raw_bytes, (decoded, passthrough_format)) = match primary_res {
            Ok(ok) => ok,
            Err(primary_err) => {
                if let Some(fallback_url) = thumbnail_fallback(url) {
                    let fb_bytes = self.fetch_raw_image(&fallback_url, max_download_bytes)?;
                    let fb_decoded = Self::decode_validated_image(&fb_bytes)?;
                    (fb_bytes, fb_decoded)
                } else {
                    return Err(primary_err);
                }
            }
        };

        let (w, h) = decoded.dimensions();
        let (normalized_bytes, content_hash, format) = if w == h
            && w <= target_side
            && w <= MAX_DIMENSION
            && let Some(orig_fmt) = passthrough_format
        {
            // Keep crisp already-square JPEG/PNG bytes verbatim without recompression loss.
            let hash = sha256_hex(&raw_bytes);
            (raw_bytes, hash, orig_fmt)
        } else {
            normalize_image_with_format(decoded, target_side)?
        };

        // Write to unique temporary file, then rename to hash-based filename
        fs::create_dir_all(images_dir)
            .map_err(|e| format!("Failed creating images directory: {e}"))?;

        let file_name = format!("{content_hash}.{}", format.extension());
        let final_path = images_dir.join(&file_name);
        let relative_path = format!("images/{file_name}");

        if !final_path.exists() {
            let temp_filename = format!(
                "{content_hash}.tmp-{}-{}.part",
                std::process::id(),
                crate::discord::artwork::cache::current_unix_timestamp()
            );
            let temp_path = images_dir.join(temp_filename);

            fs::write(&temp_path, &normalized_bytes)
                .map_err(|e| format!("Failed writing temp image file: {e}"))?;

            if let Err(e) = fs::rename(&temp_path, &final_path) {
                if e.kind() == std::io::ErrorKind::AlreadyExists
                    || e.kind() == std::io::ErrorKind::PermissionDenied
                {
                    let _ = fs::remove_file(&final_path);
                    if let Err(retry_err) = fs::rename(&temp_path, &final_path) {
                        let _ = fs::remove_file(&temp_path);
                        return Err(format!("Failed renaming temp image file: {retry_err}"));
                    }
                } else {
                    let _ = fs::remove_file(&temp_path);
                    return Err(format!("Failed renaming temp image file: {e}"));
                }
            }
        }

        Ok(DownloadedArtwork {
            local_path: final_path,
            relative_path,
            content_hash,
            bytes: normalized_bytes,
            format,
        })
    }
}

/// Download artwork from an HTTPS URL and normalize it to the cache `images/` directory.
pub fn download_and_normalize(url: &str, images_dir: &Path) -> Result<DownloadedArtwork, String> {
    download_and_normalize_with_limits(url, images_dir, MAX_IMAGE_BYTES, TARGET_MAX_SIDE)
}

/// Download artwork with configurable download size ceiling and image size.
pub fn download_and_normalize_with_limits(
    url: &str,
    images_dir: &Path,
    max_download_bytes: usize,
    target_side: u32,
) -> Result<DownloadedArtwork, String> {
    ArtworkDownloader::new()
        .map_err(|e| format!("Failed to initialize HTTP client: {e}"))?
        .download_and_normalize_with_limits(url, images_dir, max_download_bytes, target_side)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_image_center_crops_to_square_and_resizes() {
        // Landscape 2000x1000 should center-crop to 1000x1000 (fits within 1024)
        let img = image::RgbaImage::new(2000, 1000);
        let dyn_img = DynamicImage::ImageRgba8(img);

        let (bytes, hash) = normalize_image(dyn_img).expect("normalization should succeed");
        assert!(!bytes.is_empty());
        assert_eq!(hash.len(), 64);

        let decoded = image::load_from_memory(&bytes).expect("should decode back");
        assert_eq!(decoded.dimensions(), (1000, 1000));

        // YouTube 1280x720 should center-crop to 720x720 without upscaling
        let yt_img = DynamicImage::ImageRgba8(image::RgbaImage::new(1280, 720));
        let (yt_bytes, _) = normalize_image(yt_img).expect("yt normalization should succeed");
        let yt_decoded = image::load_from_memory(&yt_bytes).expect("decode yt");
        assert_eq!(yt_decoded.dimensions(), (720, 720));

        // Portrait 1000x2000 should center-crop to 1000x1000
        let portrait = DynamicImage::ImageRgba8(image::RgbaImage::new(1000, 2000));
        let (p_bytes, _) = normalize_image(portrait).expect("portrait normalization");
        let p_decoded = image::load_from_memory(&p_bytes).expect("decode portrait");
        assert_eq!(p_decoded.dimensions(), (1000, 1000));
    }

    #[test]
    fn test_normalize_image_with_custom_side() {
        let img = image::RgbaImage::new(2000, 1000);
        let dyn_img = DynamicImage::ImageRgba8(img);

        let (bytes, _hash) = normalize_image_with_side(dyn_img, 512).expect("normalization");
        let decoded = image::load_from_memory(&bytes).expect("decode");
        assert_eq!(decoded.dimensions(), (512, 512));
    }

    #[test]
    fn test_decode_validated_image_rejects_small_and_gray_placeholders() {
        let mut small_buf = Vec::new();
        DynamicImage::ImageRgb8(image::RgbImage::from_pixel(
            120,
            90,
            image::Rgb([200, 30, 30]),
        ))
        .write_to(&mut std::io::Cursor::new(&mut small_buf), ImageFormat::Jpeg)
        .unwrap();
        assert!(ArtworkDownloader::decode_validated_image(&small_buf).is_err());

        let mut gray_buf = Vec::new();
        DynamicImage::ImageRgb8(image::RgbImage::from_pixel(
            320,
            320,
            image::Rgb([128, 128, 128]),
        ))
        .write_to(&mut std::io::Cursor::new(&mut gray_buf), ImageFormat::Png)
        .unwrap();
        assert!(ArtworkDownloader::decode_validated_image(&gray_buf).is_err());
    }

    #[test]
    fn non_https_url_rejected() {
        let temp_dir = std::env::temp_dir();
        let downloader = ArtworkDownloader::new().expect("downloader init");
        for invalid_url in [
            "http://example.com/art.jpg",
            "ftp://example.com/art.jpg",
            "file:///tmp/art.jpg",
            "",
            "javascript:alert(1)",
        ] {
            let res = downloader.download_and_normalize(invalid_url, &temp_dir);
            assert!(res.is_err());
            assert!(res.unwrap_err().contains("HTTPS"));
        }
    }

    #[test]
    fn test_normalize_image_rejects_out_of_bound_dimensions() {
        // Under MIN_DIMENSION (10x10)
        let too_narrow = DynamicImage::ImageRgba8(image::RgbaImage::new(5, 50));
        assert!(normalize_image(too_narrow).is_err());

        let too_short = DynamicImage::ImageRgba8(image::RgbaImage::new(50, 8));
        assert!(normalize_image(too_short).is_err());

        // Over MAX_DIMENSION (4096x4096)
        let too_wide = DynamicImage::ImageRgba8(image::RgbaImage::new(4097, 100));
        assert!(normalize_image(too_wide).is_err());

        let too_tall = DynamicImage::ImageRgba8(image::RgbaImage::new(100, 4097));
        assert!(normalize_image(too_tall).is_err());
    }
}
