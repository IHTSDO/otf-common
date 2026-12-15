package org.ihtsdo.otf.utils;

import java.io.*;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ZipFileUtils {

	private static final long RATIO_CHECK_MIN_BYTES = 1024L * 1024L;
	private static final int BUFFER_SIZE = 64 * 1024;
	// The size of ZipInputStream's internal read buffer, which is how far it can read past the data of an entry.
	private static final int ZIP_INPUT_STREAM_READ_AHEAD = 512;
	private static final String ZIP_ENTRY = "Zip entry ";

	private ZipFileUtils() {
		// private constructor to prevent instantiation
	}
	/**
	 * Utility method for extracting files only from a zip file to a given folder not including the folder structure
	 * @param file the zip file to be extracted
	 * @param outputDir the output folder to extract the zip to.
	 * @throws IOException IOException
	 */
	public static void extractFilesFromZipToOneFolder(final File file, final String outputDir) throws IOException {
		extractFilesFromZipToOneFolder(file, outputDir, ZipExtractionLimits.DEFAULT);
	}

	/**
	 * Utility method for extracting files only from a zip file to a given folder not including the folder structure.
	 * When several entries have the same file name, the last one in the zip is kept.
	 * <p>
	 * If any limit is exceeded or the extraction fails, the files this extraction created are deleted.
	 * A file that was already in the output folder and was being overwritten is kept, but may be incomplete.
	 * @param file the zip file to be extracted
	 * @param outputDir the output folder to extract the zip to.
	 * @param limits the limits to apply
	 * @throws IOException IOException, including when a limit is exceeded
	 */
	public static void extractFilesFromZipToOneFolder(final File file, final String outputDir, final ZipExtractionLimits limits) throws IOException {
		extractDataFromZipFile(file, outputDir, true, limits);
	}

	/**
	 * Extracts a zip file to a given folder including the folder structure
	 * @param file the zip file to be extracted
	 * @param outputDir the output folder to extract the zip to.
	 * @throws IOException IOException
	 */
	public static void extractZipFile(final File file, final String outputDir) throws IOException {
		extractZipFile(file, outputDir, ZipExtractionLimits.DEFAULT);
	}

	/**
	 * Extracts a zip file to a given folder including the folder structure.
	 * <p>
	 * If any limit is exceeded or the extraction fails, the files and folders this extraction created are deleted.
	 * A file that was already in the output folder and was being overwritten is kept, but may be incomplete.
	 * @param file the zip file to be extracted
	 * @param outputDir the output folder to extract the zip to.
	 * @param limits the limits to apply
	 * @throws IOException IOException, including when a limit is exceeded
	 */
	public static void extractZipFile(final File file, final String outputDir, final ZipExtractionLimits limits) throws IOException {
		extractDataFromZipFile(file, outputDir, false, limits);
	}

	/**
	 * Checks that a zip file is within the limits without writing anything to disk, by decompressing every entry
	 * and counting the bytes it actually produces. Header values alone can't be trusted.
	 * <p>
	 * The zip is read twice: through its central directory, as {@link ZipFile} reads it, and through its local entry
	 * headers in order, as {@link ZipInputStream} reads it. A crafted zip can show different contents to each,
	 * so a zip that passes is within the limits for either kind of reader.
	 * A reader that extracts all or part of a zip that passes can't write more than {@code limits.maxTotalBytes()}.
	 * <p>
	 * A zip that {@link ZipInputStream} can't read in order is rejected, even if {@link ZipFile} can read it:
	 * for example one with a STORED (uncompressed) entry followed by a data descriptor, which some zip tools write.
	 * Its local entries can't be checked, so it can't be shown to be within the limits for every reader.
	 * @param file the zip file to check
	 * @param limits the limits to apply
	 * @throws IOException when the zip can't be read or a limit is exceeded
	 */
	public static void checkWithinLimits(final File file, final ZipExtractionLimits limits) throws IOException {
		if (file == null || !file.isFile()) {
			throw new FileNotFoundException("Zip file does not exist " + file);
		}
		if (limits == null) {
			throw new IllegalArgumentException("Limits must not be null");
		}
		checkCentralDirectoryWithinLimits(file, limits);
		checkLocalEntriesWithinLimits(file, limits);
	}

	private static void checkCentralDirectoryWithinLimits(File file, ZipExtractionLimits limits) throws IOException {
		try (ZipFile zipFile = new ZipFile(file)) {
			checkEntryCount(zipFile, limits);
			List<? extends ZipEntry> entries = Collections.list(zipFile.entries());
			checkZipBombsVulnerability(entries, file.length(), limits);
			ExtractionState state = new ExtractionState(limits);
			for (ZipEntry entry : entries) {
				if (!entry.isDirectory()) {
					try (InputStream in = zipFile.getInputStream(entry)) {
						copyWithLimits(in, OutputStream.nullOutputStream(), entry, state);
					}
				}
			}
		}
	}

	private static void checkLocalEntriesWithinLimits(File file, ZipExtractionLimits limits) throws IOException {
		try (CountingInputStream compressed = new CountingInputStream(new BufferedInputStream(new FileInputStream(file), BUFFER_SIZE));
			 ZipInputStream zipStream = new ZipInputStream(compressed)) {
			int entryCount = 0;
			long totalBytes = 0;
			byte[] buffer = new byte[BUFFER_SIZE];
			ZipEntry entry;
			while ((entry = zipStream.getNextEntry()) != null) {
				if (++entryCount > limits.maxEntries()) {
					throw new IOException("Too many entries in the zip file. The maximum allowed is " + limits.maxEntries());
				}
				long compressedStart = compressed.count;
				long entryBytes = 0;
				int read;
				while ((read = zipStream.read(buffer)) != -1) {
					entryBytes += read;
					totalBytes += read;
					if (totalBytes > limits.maxTotalBytes()) {
						throw totalSizeExceeded(totalBytes, limits);
					}
					// ZipInputStream reads ahead, so the bytes counted can be off either way by up to its read-ahead:
					// some of this entry was counted while the previous entry was read. Allowing for it means a legitimate
					// entry is never rejected; a bomb is still caught, as the allowance soon becomes small next to its output.
					long compressedBytes = compressed.count - compressedStart + ZIP_INPUT_STREAM_READ_AHEAD;
					checkCompressionRatio(entry.getName(), entryBytes, compressedBytes, limits);
				}
			}
		} catch (ZipException e) {
			ZipException unreadable = new ZipException("Zip file " + file.getName() + " can't be read entry by entry, so it can't be checked: " + e.getMessage());
			unreadable.initCause(e);
			throw unreadable;
		}
	}

	private static final class CountingInputStream extends FilterInputStream {
		private long count;

		private CountingInputStream(InputStream in) {
			super(in);
		}

		@Override
		public int read() throws IOException {
			int b = super.read();
			if (b != -1) {
				count++;
			}
			return b;
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			int n = super.read(b, off, len);
			if (n > 0) {
				count += n;
			}
			return n;
		}

		@Override
		public long skip(long n) throws IOException {
			long skipped = super.skip(n);
			count += skipped;
			return skipped;
		}
	}

	private static void extractDataFromZipFile(File file, String outputDir, boolean fileOnly, ZipExtractionLimits limits) throws IOException {
		if (file == null || !file.isFile()) {
			throw new FileNotFoundException("Zip file does not exist " + file);
		}
		if (outputDir == null) {
			throw new IllegalArgumentException("Output directory must not be null");
		}
		if (limits == null) {
			throw new IllegalArgumentException("Limits must not be null");
		}
		File outputDirFile = new File(outputDir);
		if (!outputDirFile.exists()) {
			throw new FileNotFoundException("Output dir does not exist " + outputDir);
		}
		if (!outputDirFile.isDirectory()) {
			throw new IllegalArgumentException("Output dir must be a directory " + outputDir);
		}

		try (ZipFile zipFile = new ZipFile(file)) {
			checkEntryCount(zipFile, limits);
			List<? extends ZipEntry> entries = Collections.list(zipFile.entries());
			checkZipBombsVulnerability(entries, file.length(), limits);
			List<List<ZipEntry>> tasks = extractionTasks(entries, outputDir, fileOnly);
			extractEntries(zipFile, tasks, outputDir, fileOnly, new ExtractionState(limits));
		}
	}

	/**
	 * Splits the entries into tasks that can run at the same time. The entries in one task are extracted in zip order.
	 * <p>
	 * Only the last file entry for each target path is kept: this happens when flattening entries with the same name
	 * from different folders. Entries whose target paths could be the same file on a filesystem that ignores case or
	 * Unicode normalisation (macOS, Windows) go in the same task, so that no two tasks write one file at once and the
	 * last entry in the zip wins. On other filesystems they are different files and are all extracted.
	 * Grouping more paths together than needed only costs parallelism, so the comparison errs towards grouping.
	 */
	private static List<List<ZipEntry>> extractionTasks(List<? extends ZipEntry> entries, String outputDir, boolean fileOnly) {
		List<List<ZipEntry>> tasks = new ArrayList<>();
		Map<Path, Integer> lastIndexPerTarget = new LinkedHashMap<>();
		for (int i = 0; i < entries.size(); i++) {
			ZipEntry entry = entries.get(i);
			if (entry.isDirectory()) {
				tasks.add(List.of(entry));
			} else {
				lastIndexPerTarget.put(targetPath(outputDir, entry, fileOnly).normalize(), i);
			}
		}
		Map<String, List<ZipEntry>> filesPerFoldedTarget = new LinkedHashMap<>();
		lastIndexPerTarget.entrySet().stream()
				.sorted(Map.Entry.comparingByValue())
				.forEach(kept -> filesPerFoldedTarget
						.computeIfAbsent(foldedPath(kept.getKey()), key -> new ArrayList<>())
						.add(entries.get(kept.getValue())));
		tasks.addAll(filesPerFoldedTarget.values());
		return tasks;
	}

	private static String foldedPath(Path path) {
		return Normalizer.normalize(path.toString(), Normalizer.Form.NFC).toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
	}

	private static Path targetPath(String outputDir, ZipEntry entry, boolean fileOnly) {
		if (fileOnly) {
			// Extract only the file name
			return Paths.get(outputDir, Paths.get(entry.getName()).getFileName().toString());
		}
		return Paths.get(outputDir, entry.getName());
	}

	/**
	 * Extracts the tasks in parallel. If any of them fails, the paths this extraction created are deleted
	 * and the most relevant failure is thrown.
	 */
	private static void extractEntries(ZipFile zipFile, List<List<ZipEntry>> tasks, String outputDir, boolean fileOnly, ExtractionState state) throws IOException {
		int threads = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), tasks.size()));
		List<Future<?>> futures = new ArrayList<>(tasks.size());
		// Every task must have finished before the failures are collected, so that cleanup can't race a task still writing.
		try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
			for (List<ZipEntry> task : tasks) {
				futures.add(executor.submit(() -> extractTask(zipFile, task, outputDir, fileOnly, state)));
			}
		}
		Throwable failure = null;
		for (Future<?> future : futures) {
			Throwable taskFailure = failureOf(future, zipFile.getName());
			if (failureRank(taskFailure) > failureRank(failure)) {
				failure = taskFailure;
			}
		}
		if (failure == null) {
			return;
		}
		deleteCreatedPaths(state.createdPaths, failure);
		if (failure instanceof Error error) {
			throw error;
		}
		throw (IOException) failure;
	}

	private static Void extractTask(ZipFile zipFile, List<ZipEntry> task, String outputDir, boolean fileOnly, ExtractionState state) throws IOException {
		boolean succeeded = false;
		try {
			for (ZipEntry entry : task) {
				if (state.failed.get()) {
					break;
				}
				extractEntry(zipFile, entry, outputDir, fileOnly, state);
			}
			succeeded = true;
		} finally {
			// Any failure, an Error included, stops the other tasks.
			if (!succeeded) {
				state.failed.set(true);
			}
		}
		return null;
	}

	/**
	 * @return null if the task succeeded, otherwise an Error, or an IOException wrapping anything else
	 */
	private static Throwable failureOf(Future<?> future, String zipFileName) {
		try {
			future.get();
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			InterruptedIOException interrupted = new InterruptedIOException("Interrupted while extracting " + zipFileName);
			interrupted.initCause(e);
			return interrupted;
		} catch (ExecutionException e) {
			Throwable cause = e.getCause();
			return cause instanceof Error || cause instanceof IOException ? cause : new IOException(cause.getMessage(), cause);
		}
	}

	/**
	 * An Error outranks everything, and a real failure outranks an entry that was only stopped because of it.
	 */
	private static int failureRank(Throwable failure) {
		if (failure == null) {
			return 0;
		}
		if (failure instanceof ExtractionAbortedException) {
			return 1;
		}
		return failure instanceof Error ? 3 : 2;
	}

	/**
	 * Checks the sizes the central directory declares. The uncompressed sizes are also enforced while extracting.
	 * The compressed sizes must not add up to more than the file holds: otherwise an entry could declare a compressed
	 * size larger than its real data, to make its compression ratio look lower than it is.
	 */
	/**
	 * Checks the number of entries the zip's end header declares, before any entry is read into memory.
	 */
	private static void checkEntryCount(ZipFile zipFile, ZipExtractionLimits limits) throws IOException {
		if (zipFile.size() > limits.maxEntries()) {
			throw new IOException("Too many entries in the zip file. Found " + zipFile.size() + " entries but the maximum allowed is " + limits.maxEntries());
		}
	}

	private static void checkZipBombsVulnerability(List<? extends ZipEntry> entryList, long zipFileLength, ZipExtractionLimits limits) throws IOException {
		if (entryList.size() > limits.maxEntries()) {
			throw new IOException("Too many entries in the zip file. Found " + entryList.size() + " entries but the maximum allowed is " + limits.maxEntries());
		}
		long totalSizeArchive = 0;
		long totalCompressedSize = 0;
		for (ZipEntry entry : entryList) {
			long compressedSize = entry.getCompressedSize();
			if (compressedSize < 0) {
				throw new IOException(ZIP_ENTRY + entry.getName() + " does not declare its compressed size");
			}
			totalCompressedSize += compressedSize;
			if (totalCompressedSize > zipFileLength) {
				throw new IOException("Zip entries' compressed sizes add up to more than the " + zipFileLength
						+ " bytes in the zip file, so at least one is wrong");
			}
			if (entry.isDirectory()) {
				continue;
			}
			long size = entry.getSize();
			if (size < 0) {
				throw new IOException(ZIP_ENTRY + entry.getName() + " does not declare its uncompressed size");
			}
			totalSizeArchive += size;
			if (totalSizeArchive > limits.maxTotalBytes()) {
				throw totalSizeExceeded(totalSizeArchive, limits);
			}
			checkCompressionRatio(entry, size, limits);
		}
	}

	private static void checkCompressionRatio(ZipEntry entry, long uncompressedBytes, ZipExtractionLimits limits) throws IOException {
		checkCompressionRatio(entry.getName(), uncompressedBytes, entry.getCompressedSize(), limits);
	}

	private static void checkCompressionRatio(String entryName, long uncompressedBytes, long compressedSize, ZipExtractionLimits limits) throws IOException {
		if (!limits.isCompressionRatioChecked() || uncompressedBytes <= RATIO_CHECK_MIN_BYTES) {
			return;
		}
		double ratio = compressedSize > 0 ? (double) uncompressedBytes / compressedSize : Double.POSITIVE_INFINITY;
		if (ratio > limits.maxCompressionRatio()) {
			throw new IOException("Compression ratio of zip entry " + entryName + " exceeds limit. Found " + ratio
					+ " but the maximum allowed is " + limits.maxCompressionRatio());
		}
	}

	private static IOException totalSizeExceeded(long totalBytes, ZipExtractionLimits limits) {
		return new IOException("Total uncompressed size exceeds limit. Found " + totalBytes + " bytes but the maximum allowed is " + limits.maxTotalBytes() + " bytes");
	}

	private static void extractEntry(ZipFile zipFile, ZipEntry entry, String outputDir, boolean extractFileOnly, ExtractionState state) throws IOException {
		Path outputPath = targetPath(outputDir, entry, extractFileOnly);
		String canonicalFilePath = outputPath.toFile().getCanonicalPath();
		// Check for Zip Slip vulnerability
		String canonicalOutputDir = Paths.get(outputDir).toFile().getCanonicalPath();
		if (!canonicalFilePath.startsWith(canonicalOutputDir + File.separator)) {
			throw new IOException("Entry is outside of the target directory: " + entry.getName());
		}
		if (extractFileOnly && entry.isDirectory()) {
			return;
		}
		if (entry.isDirectory()) {
			createDirectories(outputPath, state.createdPaths);
		} else {
			if (!extractFileOnly) {
				createDirectories(outputPath.getParent(), state.createdPaths);
			}
			try (InputStream in = zipFile.getInputStream(entry);
				 OutputStream out = new BufferedOutputStream(openForWrite(outputPath, state.createdPaths), BUFFER_SIZE)) {
				copyWithLimits(in, out, entry, state);
			}
		}
	}

	/**
	 * Opens the file for writing, and records it for cleanup only if this extraction created it.
	 * A file that was there before is overwritten but never deleted.
	 */
	private static OutputStream openForWrite(Path path, Collection<Path> createdPaths) throws IOException {
		try {
			OutputStream out = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			createdPaths.add(path);
			return out;
		} catch (FileAlreadyExistsException e) {
			// Not following a symlink means a link swapped in after the Zip Slip check can't redirect the write.
			return Files.newOutputStream(path, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
		}
	}

	private static void copyWithLimits(InputStream in, OutputStream out, ZipEntry entry, ExtractionState state) throws IOException {
		ZipExtractionLimits limits = state.limits;
		long declaredSize = entry.getSize();
		long entryBytes = 0;
		byte[] buffer = new byte[BUFFER_SIZE];
		int read;
		while ((read = in.read(buffer)) != -1) {
			if (state.failed.get()) {
				throw new ExtractionAbortedException(entry.getName());
			}
			entryBytes += read;
			if (entryBytes > declaredSize) {
				throw new IOException(ZIP_ENTRY + entry.getName() + " is larger than its declared size of " + declaredSize + " bytes");
			}
			long totalBytes = state.totalBytes.addAndGet(read);
			if (totalBytes > limits.maxTotalBytes()) {
				throw totalSizeExceeded(totalBytes, limits);
			}
			checkCompressionRatio(entry, entryBytes, limits);
			out.write(buffer, 0, read);
		}
	}

	private static void createDirectories(Path dir, Collection<Path> createdPaths) throws IOException {
		Path missing = dir;
		while (missing != null && !Files.exists(missing)) {
			createdPaths.add(missing);
			missing = missing.getParent();
		}
		Files.createDirectories(dir);
	}

	private static void deleteCreatedPaths(Collection<Path> createdPaths, Throwable failure) {
		// Deepest first, so that folders are empty by the time they are reached.
		List<Path> paths = createdPaths.stream().distinct()
				.sorted(Comparator.comparingInt(Path::getNameCount).reversed())
				.toList();
		for (Path path : paths) {
			try {
				Files.deleteIfExists(path);
			} catch (DirectoryNotEmptyException e) {
				// Holds files that were there before the extraction
			} catch (IOException e) {
				failure.addSuppressed(e);
			}
		}
	}

	private static final class ExtractionState {
		private final ZipExtractionLimits limits;
		private final AtomicLong totalBytes = new AtomicLong();
		private final AtomicBoolean failed = new AtomicBoolean();
		private final Collection<Path> createdPaths = new ConcurrentLinkedQueue<>();

		private ExtractionState(ZipExtractionLimits limits) {
			this.limits = limits;
		}
	}

	private static final class ExtractionAbortedException extends IOException {
		private ExtractionAbortedException(String entryName) {
			super("Extraction of " + entryName + " stopped because another entry failed");
		}
	}


	/**
     * Zip it
     * @param zipFile output ZIP file location
	 * @param sourceFileDir source file directory
	 * @throws IOException IOException
	 * @throws FileNotFoundException file not found exception
     */
	public static void zip(final String sourceFileDir, final String zipFile) throws IOException {
		Path sourceDirPath = Paths.get(sourceFileDir);
		if (!Files.exists(sourceDirPath)) {
			throw new FileNotFoundException("Source directory does not exist: " + sourceFileDir);
		}
		String rootFolderName = sourceDirPath.getFileName().toString();
		try (ZipOutputStream zipOutputStream = new ZipOutputStream(new FileOutputStream(zipFile));
			 Stream<Path> walk = Files.walk(sourceDirPath)) {
				walk.forEach(path -> {
				String zipEntryName = rootFolderName + "/" + sourceDirPath.relativize(path);
				try {
					if (Files.isDirectory(path)) {
						if (!zipEntryName.endsWith("/")) {
							zipEntryName += "/";
						}
						ZipEntry dirEntry = new ZipEntry(zipEntryName);
						zipOutputStream.putNextEntry(dirEntry);
					} else {
						ZipEntry fileEntry = new ZipEntry(zipEntryName);
						zipOutputStream.putNextEntry(fileEntry);
						Files.copy(path, zipOutputStream);
					}
					zipOutputStream.closeEntry();
				} catch (IOException e) {
					throw new UncheckedIOException("Error while zipping: " + path + " - " + e.getMessage(), e);
				}
			});
		}
	}

	public static List<String> listFiles(final File zipFile) throws IOException {
		List<String> fileList;
		try (ZipFile zipFileToOpen = new ZipFile(zipFile)) {
			fileList = zipFileToOpen.stream().filter(file -> !file.isDirectory()).map(ZipEntry::getName).toList();
		}
		return fileList;
	}
}
