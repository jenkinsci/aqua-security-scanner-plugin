package org.jenkinsci.plugins.aquadockerscannerbuildstep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import hudson.FilePath;
import hudson.Launcher;
import hudson.Proc;
import hudson.model.FreeStyleBuild;
import hudson.model.TaskListener;
import hudson.util.Secret;
import hudson.util.StreamTaskListener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.jvnet.hudson.test.JenkinsRule;

/**
 * Error paths in {@link ScannerExecuter} that must fail only the build, never the controller.
 */
public class ScannerExecuterRobustnessTest {

	@Rule
	public JenkinsRule j = new JenkinsRule();

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private FreeStyleBuild build;
	private ByteArrayOutputStream log;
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
		log = new ByteArrayOutputStream();
		listener = new StreamTaskListener(log, StandardCharsets.UTF_8);
	}

	private int execute(RecordingLauncher launcher, String locationType, String containerRuntime,
			String runtimeDirectory) throws Exception {
		return ScannerExecuter.execute(build, new FilePath(tmp.newFolder()), launcher, listener, "scanout.html",
				"registry.aquasec.com/scanner:2022.4.805", "https://aqua.example.com", "user",
				Secret.fromString("password"), Secret.fromString(""), 0,
				"", locationType, "myorg/myapp:1.0", "Docker Hub", false, "library/alpine:3.19",
				false, false, false, "", false,
				null, null, null, "/tmp/img.tar", containerRuntime, "", runtimeDirectory);
	}

	private String log() {
		return new String(log.toByteArray(), StandardCharsets.UTF_8);
	}

	/** Used to call System.exit(1), which stopped the Jenkins controller JVM (and this test fork). */
	@Test
	public void podmanWithDockerArchiveFailsBuildWithoutExiting() throws Exception {
		RecordingLauncher launcher = new RecordingLauncher(listener);
		assertEquals(-1, execute(launcher, "dockerarchive", "podman", ""));
		assertNull("scanner must not be launched", launcher.cmds);
		assertTrue(log().contains("Podman is not supported with docker-archive"));
	}

	/** Jobs saved before runtimeDirectory existed load it as null; used to NPE into "Scanning failed.". */
	@Test
	public void nullRuntimeDirectoryIsTreatedAsEmpty() throws Exception {
		for (String runtime : new String[] {"docker", "podman"}) {
			RecordingLauncher launcher = new RecordingLauncher(listener);
			execute(launcher, "local", runtime, null);
			assertNotNull(runtime + ": scanner command was never built: " + log(), launcher.cmds);
			assertEquals(runtime, launcher.cmds.get(0));
		}
		assertTrue(!log().contains("NullPointerException"));
	}

	/** Plain-text scanner output (e.g. proxy errors) used to throw StringIndexOutOfBoundsException. */
	@Test
	public void plainTextOutputIsLoggedAndLeftUnchanged() throws Exception {
		String output = "failed validating CyberCenter connection: dial tcp: i/o timeout\n";
		FilePath target = new FilePath(tmp.newFile("scanout.html"));
		target.write(output, "UTF-8");

		ScannerExecuter.cleanBuildOutput(output, target, listener);

		assertTrue(log().contains("failed validating CyberCenter connection"));
		assertEquals(output, target.readToString());
	}

	@Test
	public void htmlOutputIsExtractedAndSurroundingTextLogged() throws Exception {
		String html = "<!DOCTYPE html><html><body>report</body></html>";
		String output = "scan started\n" + html + "\ntrailer";
		FilePath target = new FilePath(tmp.newFile("scanout.html"));

		ScannerExecuter.cleanBuildOutput(output, target, listener);

		assertEquals(html, target.readToString());
		assertTrue(log().contains("scan started"));
	}
}
