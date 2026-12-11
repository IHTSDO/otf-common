package org.snomed.module.storage;

import org.ihtsdo.otf.exception.ScriptException;
import org.ihtsdo.otf.resourcemanager.ResourceManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.snomed.module.storage.MetadataDiscrepancy.Type;
import org.snomed.otf.script.utils.FileUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.ihtsdo.otf.RF2Constants.SCTID_CORE_MODULE;

/**
 * Compares a package's metadata.json against the package itself and its location in the MSC, reporting
 * every discrepancy found.  Read only: nothing is ever written.
 */
class CheckModuleMetadata {
	private static final Logger LOGGER = LoggerFactory.getLogger(CheckModuleMetadata.class);

	private static final String SLASH = "/";
	private static final String METADATA_JSON = "metadata.json";
	private static final String MD5_SUFFIX = ".md5";
	private static final String DELIVERABLES = ModuleStorageCoordinator.ADDITIONAL_DELIVERABLES + SLASH;

	//<directory>/<codeSystem>_<moduleId>/<effectiveTime>/<file>
	private static final Pattern PACKAGE_FILE = Pattern.compile("^([^/]+)/([A-Za-z][A-Za-z0-9-]*)_(\\d+)/(\\d{8})/(.+)$");

	private final ResourceManager remoteStorageManager;
	private final RF2Service rf2Service;

	CheckModuleMetadata(ResourceManager remoteStorageManager, RF2Service rf2Service) {
		this.remoteStorageManager = remoteStorageManager;
		this.rf2Service = rf2Service;
	}

	/**
	 * @return discrepancies for every package location in the directory that matches the filter (if given), keyed by location.  A location with
	 * no discrepancies is included with an empty list, so callers can see what was checked.
	 */
	Map<String, List<MetadataDiscrepancy>> check(String directory, Pattern locationFilter) {
		Map<String, Set<String>> filesByLocation = listFilesByLocation(directory);
		if (locationFilter != null) {
			filesByLocation.keySet().removeIf(location -> !locationFilter.matcher(location).find());
		}
		Map<String, List<MetadataDiscrepancy>> discrepanciesByLocation = new LinkedHashMap<>();
		int count = 0;
		for (Map.Entry<String, Set<String>> entry : filesByLocation.entrySet()) {
			count++;
			LOGGER.info("Checking metadata {} of {}: {}", count, filesByLocation.size(), entry.getKey());
			discrepanciesByLocation.put(entry.getKey(), check(entry.getKey(), entry.getValue()));
		}
		return discrepanciesByLocation;
	}

	List<MetadataDiscrepancy> check(String directory, String codeSystem, String moduleId, String effectiveTime) {
		String location = directory + SLASH + codeSystem + "_" + moduleId + SLASH + effectiveTime;
		Set<String> files = listFilesByLocation(location).getOrDefault(location, Collections.emptySet());
		return check(location, files);
	}

	private Map<String, Set<String>> listFilesByLocation(String prefix) {
		Map<String, Set<String>> filesByLocation = new TreeMap<>();
		for (String path : remoteStorageManager.doListFilenames(prefix + SLASH)) {
			Matcher matcher = PACKAGE_FILE.matcher(path);
			if (matcher.matches()) {
				String file = matcher.group(5);
				String location = path.substring(0, path.length() - file.length() - 1);
				filesByLocation.computeIfAbsent(location, k -> new TreeSet<>()).add(file);
			}
		}
		return filesByLocation;
	}

	private List<MetadataDiscrepancy> check(String location, Set<String> files) {
		List<MetadataDiscrepancy> discrepancies = new ArrayList<>();
		if (!files.contains(METADATA_JSON)) {
			discrepancies.add(new MetadataDiscrepancy(location, Type.METADATA_MISSING, "Files present: " + files));
			return discrepancies;
		}

		ModuleMetadata metadata;
		try (InputStream inputStream = remoteStorageManager.readResourceStream(location + SLASH + METADATA_JSON)) {
			metadata = FileUtils.convertToObject(inputStream, ModuleMetadata.class);
		} catch (IOException | ScriptException e) {
			discrepancies.add(new MetadataDiscrepancy(location, Type.METADATA_UNREADABLE, e.getMessage()));
			return discrepancies;
		}

		checkLocation(location, metadata, discrepancies);
		checkFiles(location, metadata, files, discrepancies);
		if (!Boolean.TRUE.equals(metadata.getPublished())) {
			discrepancies.add(new MetadataDiscrepancy(location, Type.NOT_PUBLISHED, "published is " + metadata.getPublished()));
		}

		if (metadata.getFilename() != null && files.contains(metadata.getFilename())) {
			checkPackage(location, metadata, files, discrepancies);
		}
		return discrepancies;
	}

	private void checkLocation(String location, ModuleMetadata metadata, List<MetadataDiscrepancy> discrepancies) {
		Matcher matcher = PACKAGE_FILE.matcher(location + SLASH + METADATA_JSON);
		if (!matcher.matches()) {
			return;
		}
		addIfDifferent(discrepancies, location, Type.CODE_SYSTEM_MISMATCH, matcher.group(2), metadata.getCodeSystemShortName());
		addIfDifferent(discrepancies, location, Type.MODULE_MISMATCH, matcher.group(3), metadata.getIdentifyingModuleId());
		addIfDifferent(discrepancies, location, Type.EFFECTIVE_TIME_MISMATCH, matcher.group(4), metadata.getEffectiveTimeString());
	}

	private void checkFiles(String location, ModuleMetadata metadata, Set<String> files, List<MetadataDiscrepancy> discrepancies) {
		String filename = metadata.getFilename();
		if (filename == null || !files.contains(filename)) {
			discrepancies.add(new MetadataDiscrepancy(location, Type.PACKAGE_MISSING, "metadata.json names " + filename + ", files present: " + files));
		} else if (!files.contains(filename + MD5_SUFFIX)) {
			discrepancies.add(new MetadataDiscrepancy(location, Type.MD5_FILE_MISSING, filename + MD5_SUFFIX));
		}

		for (String file : files) {
			boolean expected = file.equals(METADATA_JSON)
					|| file.equals(filename)
					|| file.equals(filename + MD5_SUFFIX)
					|| file.equals(ModuleStorageCoordinator.ADDITIONAL_DELIVERABLES)
					|| file.startsWith(DELIVERABLES);
			if (!expected) {
				discrepancies.add(new MetadataDiscrepancy(location, Type.UNEXPECTED_FILE, file));
			}
		}
	}

	private void checkPackage(String location, ModuleMetadata metadata, Set<String> files, List<MetadataDiscrepancy> discrepancies) {
		String packagePath = location + SLASH + metadata.getFilename();
		File rf2Package = null;
		try {
			rf2Package = download(packagePath);
			String actualMD5 = FileUtils.getMD5(rf2Package).orElse(null);
			addIfDifferent(discrepancies, location, Type.MD5_MISMATCH, actualMD5, metadata.getFileMD5());
			if (files.contains(metadata.getFilename() + MD5_SUFFIX)) {
				addIfDifferent(discrepancies, location, Type.MD5_FILE_MISMATCH, actualMD5, readMD5File(packagePath + MD5_SUFFIX));
			}

			Set<String> composition = rf2Service.getUniqueModuleIds(rf2Package, false);
			Set<String> recordedComposition = metadata.getCompositionModuleIds() == null ? Collections.emptySet() : new TreeSet<>(metadata.getCompositionModuleIds());
			addIfDifferent(discrepancies, location, Type.COMPOSITION_MISMATCH, new TreeSet<>(composition).toString(), recordedComposition.toString());
			addIfDifferent(discrepancies, location, Type.EDITION_MISMATCH, String.valueOf(composition.contains(SCTID_CORE_MODULE)), String.valueOf(metadata.getEdition()));

			checkDependencies(location, metadata, rf2Service.getMDRS(rf2Package, false), composition, discrepancies);
		} catch (IOException | ScriptException e) {
			discrepancies.add(new MetadataDiscrepancy(location, Type.PACKAGE_UNREADABLE, e.getMessage()));
		} finally {
			deleteQuietly(rf2Package);
		}
	}

	/**
	 * Every module the package declares a dependency on (in its MDRS) should be covered by a recorded
	 * dependency of the same effective time, and every recorded dependency should cover at least one.
	 */
	private void checkDependencies(String location, ModuleMetadata metadata, Set<RF2Row> mdrsRows, Set<String> composition, List<MetadataDiscrepancy> discrepancies) {
		List<ModuleMetadata> recorded = metadata.getDependencies() == null ? Collections.emptyList() : metadata.getDependencies();
		Set<ModuleMetadata> used = new HashSet<>();
		for (RF2Row row : ModuleStorageCoordinator.filterLatestTargetEffectiveTime(mdrsRows)) {
			String moduleId = row.getColumn(RF2Service.REFERENCED_COMPONENT_ID);
			String targetEffectiveTime = row.getColumn(RF2Service.TARGET_EFFECTIVE_TIME);
			if (composition.contains(moduleId)) {
				//A dependency within the package itself is not an external dependency
				continue;
			}
			Optional<ModuleMetadata> covering = recorded.stream()
					.filter(d -> covers(d, moduleId, targetEffectiveTime))
					.findFirst();
			if (covering.isPresent()) {
				used.add(covering.get());
			} else {
				discrepancies.add(new MetadataDiscrepancy(location, Type.DEPENDENCY_MISSING, moduleId + " at " + targetEffectiveTime));
			}
		}

		for (ModuleMetadata dependency : recorded) {
			if (!used.contains(dependency)) {
				discrepancies.add(new MetadataDiscrepancy(location, Type.DEPENDENCY_UNEXPECTED,
						dependency.getCodeSystemShortName() + "_" + dependency.getIdentifyingModuleId() + " at " + dependency.getEffectiveTimeString()));
			}
		}
	}

	private boolean covers(ModuleMetadata dependency, String moduleId, String effectiveTime) {
		boolean moduleCovered = moduleId.equals(dependency.getIdentifyingModuleId())
				|| (dependency.getCompositionModuleIds() != null && dependency.getCompositionModuleIds().contains(moduleId));
		return moduleCovered && effectiveTime.equals(dependency.getEffectiveTimeString());
	}

	private File download(String resourcePath) throws IOException {
		File file = Files.createTempFile("msc-check-", ".zip").toFile();
		try (InputStream inputStream = remoteStorageManager.readResourceStream(resourcePath)) {
			Files.copy(inputStream, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		return file;
	}

	private String readMD5File(String resourcePath) throws IOException {
		try (InputStream inputStream = remoteStorageManager.readResourceStream(resourcePath)) {
			String content = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8).trim();
			//Allow for the "<md5>  <filename>" format as well as the bare md5
			return content.split("\\s+")[0];
		}
	}

	private void addIfDifferent(List<MetadataDiscrepancy> discrepancies, String location, Type type, String expected, String recorded) {
		if (!Objects.equals(expected, recorded)) {
			discrepancies.add(new MetadataDiscrepancy(location, type, "expected " + expected + ", recorded " + recorded));
		}
	}

	private void deleteQuietly(File file) {
		if (file != null) {
			try {
				Files.deleteIfExists(file.toPath());
			} catch (IOException e) {
				LOGGER.warn("Failed to delete temporary file {}", file, e);
			}
		}
	}
}
