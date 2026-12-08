package org.jenkinsci.plugins.aquadockerscannerbuildstep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import hudson.FilePath;
import hudson.Launcher;
import hudson.Proc;
import hudson.model.FreeStyleBuild;
import hudson.model.TaskListener;
import hudson.util.Secret;
import hudson.util.StreamTaskListener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.jvnet.hudson.test.JenkinsRule;

/**
 * Verifies that the global "Additional docker run options" reach the scanner
 * {@code run} command for every image location and container runtime.
 *
 * Regression test for JENKINS-76372 / SLK-129105: since 3.2.7 the options were
 * dropped for LOCAL scans on Docker and rootless Podman, so proxy env vars never
 * reached the scanner container.
 */
public class ScannerExecuterRunOptionsTest {

	private static final String RUN_OPTIONS =
			"--env HTTP_PROXY=http://proxy:3128 --env HTTPS_PROXY=http://proxy:3128 --env NO_PROXY=aqua.example.com";
	private static final List<String> RUN_OPTION_TOKENS = Arrays.asList(
			"--env", "HTTP_PROXY=http://proxy:3128",
			"--env", "HTTPS_PROXY=http://proxy:3128",
			"--env", "NO_PROXY=aqua.example.com");

	@Rule
	public JenkinsRule j = new JenkinsRule();

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private FreeStyleBuild build;
	private TaskListener listener;

	/** Captures the command line and aborts before any process is started. */
	private static final class RecordingLauncher extends Launcher.LocalLauncher {
		private List<String> cmds;

		RecordingLauncher(TaskListener listener) {
			super(listener);
		}

		@Override
		public Proc launch(ProcStarter starter) throws IOException {
			cmds = new ArrayList<>(starter.cmds());
			throw new IOException("command recorded by test; not launching");
		}
	}

	@Before
	public void setUp() throws Exception {
		build = j.buildAndAssertSuccess(j.createFreeStyleProject());
		listener = StreamTaskListener.fromStdout();
	}

	private List<String> scanCommand(String runOptions, String locationType, String containerRuntime,
			String runtimeDirectory, String scannerPath) throws Exception {
		RecordingLauncher launcher = new RecordingLauncher(listener);
		ScannerExecuter.execute(build, new FilePath(tmp.newFolder()), launcher, listener, "scanout.html",
				"registry.aquasec.com/scanner:2022.4.805", "https://aqua.example.com", "user",
				Secret.fromString("password"), Secret.fromString(""), 0,
				runOptions, locationType, "myorg/myapp:1.0", "Docker Hub", false, "library/alpine:3.19",
				false, false, false, "", false,
				null, null, null, "/tmp/img.tar", containerRuntime, scannerPath, runtimeDirectory);
		assertNotNull("scanner command was never launched", launcher.cmds);
		return launcher.cmds;
	}

	/** Run options must be present, contiguous, and placed before {@code --rm}. */
	private static void assertRunOptionsBeforeRm(List<String> cmds) {
		int start = cmds.indexOf(RUN_OPTION_TOKENS.get(0));
		assertTrue("run options missing from: " + cmds, start >= 0);
		assertEquals("run options not contiguous in: " + cmds,
				RUN_OPTION_TOKENS, cmds.subList(start, Math.min(start + RUN_OPTION_TOKENS.size(), cmds.size())));
		assertTrue("run options must precede --rm in: " + cmds, start < cmds.indexOf("--rm"));
	}

	@Test
	public void localScanWithDefaultRuntimeIncludesRunOptions() throws Exception {
		List<String> cmds = scanCommand(RUN_OPTIONS, "local", "", "", "");
		assertEquals("docker", cmds.get(0));
		assertRunOptionsBeforeRm(cmds);
	}

	@Test
	public void localScanWithDockerRuntimeIncludesRunOptions() throws Exception {
		List<String> cmds = scanCommand(RUN_OPTIONS, "local", "docker", "", "");
		assertRunOptionsBeforeRm(cmds);
		assertTrue(cmds.contains("/var/run/docker.sock:/var/run/docker.sock"));
	}

	@Test
	public void localScanWithRootlessPodmanIncludesRunOptions() throws Exception {
		List<String> cmds = scanCommand(RUN_OPTIONS, "local", "podman", "/run/user/1000", "");
		assertEquals("podman", cmds.get(0));
		assertRunOptionsBeforeRm(cmds);
		assertTrue(cmds.contains("--socket=podman"));
	}

	@Test
	public void localFileSystemScanWithPodmanIncludesRunOptions() throws Exception {
		List<String> cmds = scanCommand(RUN_OPTIONS, "local", "podman", "", "/opt/aquasec/scannercli");
		assertRunOptionsBeforeRm(cmds);
		assertTrue("run options must follow the custom entrypoint",
				cmds.indexOf("--entrypoint=/aquasec/scannercli") < cmds.indexOf(RUN_OPTION_TOKENS.get(0)));
		assertTrue(cmds.contains("--fs-scan"));
	}

	@Test
	public void hostedScanIncludesRunOptions() throws Exception {
		assertRunOptionsBeforeRm(scanCommand(RUN_OPTIONS, "hosted", "", "", ""));
	}

	@Test
	public void dockerArchiveScanIncludesRunOptions() throws Exception {
		assertRunOptionsBeforeRm(scanCommand(RUN_OPTIONS, "dockerarchive", "", "", ""));
	}

	@Test
	public void localScanWithEmptyRunOptionsAddsNothing() throws Exception {
		List<String> cmds = scanCommand("", "local", "", "", "");
		int buildNumber = cmds.indexOf("-e") + 5; // -e BUILD_JOB_NAME= -e BUILD_URL= -e BUILD_NUMBER=
		assertTrue(cmds.get(buildNumber).startsWith("BUILD_NUMBER="));
		assertEquals("--rm", cmds.get(buildNumber + 1));
	}
}
