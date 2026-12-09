package de.ibourk.cda;

/** Entry point for the {@code cda-narrative-audit} CLI jar. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(Cli.run(args, System.out, System.err));
    }
}
