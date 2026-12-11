package org.snomed.module.storage;

/**
 * A difference between what a package's metadata.json says and what is actually true of the package
 * and its location in the MSC.
 */
public class MetadataDiscrepancy {

	public enum Type {
		METADATA_MISSING,
		METADATA_UNREADABLE,
		PACKAGE_MISSING,
		PACKAGE_UNREADABLE,
		CODE_SYSTEM_MISMATCH,
		MODULE_MISMATCH,
		EFFECTIVE_TIME_MISMATCH,
		MD5_MISMATCH,
		MD5_FILE_MISSING,
		MD5_FILE_MISMATCH,
		NOT_PUBLISHED,
		COMPOSITION_MISMATCH,
		EDITION_MISMATCH,
		DEPENDENCY_MISSING,
		DEPENDENCY_UNEXPECTED,
		UNEXPECTED_FILE
	}

	private final String location;
	private final Type type;
	private final String detail;

	public MetadataDiscrepancy(String location, Type type, String detail) {
		this.location = location;
		this.type = type;
		this.detail = detail;
	}

	public String getLocation() {
		return location;
	}

	public Type getType() {
		return type;
	}

	public String getDetail() {
		return detail;
	}

	@Override
	public String toString() {
		return location + " " + type + ": " + detail;
	}
}
