package it.plancia.app;

/** An open terminal. */
interface Shell {
    void write(String s);

    void resize(int cols, int rows);

    void close();
}
