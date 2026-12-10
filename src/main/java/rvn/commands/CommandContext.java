package rvn.commands;
import rvn.util.Hasher;
import rvn.project.Project;

import rvn.build.BuildIt;
import rvn.watcher.EventWatcher;
import rvn.watcher.PathWatcher;
import rvn.Rvn;

/**
 * Dependencies shared by the command handler groups. Passed to each
 * {@code *Commands} group so the groups don't reach back into the
 * singletons directly.
 *
 * @author wozza
 */
record CommandContext(Rvn rvn, Project project, BuildIt buildIt, Hasher hasher, EventWatcher eventWatcher, PathWatcher pathWatcher) {
}