package rvn.commands;

/**
 * A command group identity supplied by a command container class e.g.
 * {@link OutputCommands}. Groups are offered once as completion candidates
 * with their own description - individual {@link CommandHandler}s only
 * contribute their name.
 *
 * @author wozza
 */
record CommandGroup(String name, String description) {
}