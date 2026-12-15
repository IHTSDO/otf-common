package org.ihtsdo.otf.utils;

/**
 * Limits applied when extracting a zip file.
 * @param maxTotalBytes maximum number of bytes that may be written across all entries
 * @param maxEntries maximum number of entries in the zip file
 * @param maxCompressionRatio maximum uncompressed/compressed ratio of an entry over 1 MB; zero or less disables the check
 */
public record ZipExtractionLimits(long maxTotalBytes, int maxEntries, double maxCompressionRatio) {

	public static final long DEFAULT_MAX_TOTAL_BYTES = 10_000_000_000L;
	public static final int DEFAULT_MAX_ENTRIES = 10_000;
	public static final ZipExtractionLimits DEFAULT = new ZipExtractionLimits(DEFAULT_MAX_TOTAL_BYTES, DEFAULT_MAX_ENTRIES, 0);

	public ZipExtractionLimits {
		if (maxTotalBytes <= 0) {
			throw new IllegalArgumentException("maxTotalBytes must be positive");
		}
		if (maxEntries <= 0) {
			throw new IllegalArgumentException("maxEntries must be positive");
		}
		if (Double.isNaN(maxCompressionRatio)) {
			throw new IllegalArgumentException("maxCompressionRatio must be a number");
		}
	}

	public boolean isCompressionRatioChecked() {
		return maxCompressionRatio > 0;
	}

	public ZipExtractionLimits withMaxTotalBytes(long maxTotalBytes) {
		return new ZipExtractionLimits(maxTotalBytes, maxEntries, maxCompressionRatio);
	}
}
