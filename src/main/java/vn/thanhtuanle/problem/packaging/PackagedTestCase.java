package vn.thanhtuanle.problem.packaging;

import vn.thanhtuanle.problem.dto.TestCasePoints;

/**
 * One test case read from a package: its name (the file stem), both files, whether it is a sample, and its points (null
 * when the package gives it none).
 */
public record PackagedTestCase(String name, byte[] input, byte[] output, boolean sample, TestCasePoints points) {
}
