package es.spectral.menu.cosmetics;

import java.util.Objects;

/** Equipped cosmetics per slot (Java 8 port of Loadout record). */
public final class Loadout {

    public static final Loadout EMPTY = new Loadout(null, null, null, null);

    private final String espalda;
    private final String cuello;
    private final String cabeza;
    private final String elitros;

    public Loadout(String espalda, String cuello, String cabeza, String elitros) {
        this.espalda = espalda;
        this.cuello = cuello;
        this.cabeza = cabeza;
        this.elitros = elitros;
    }

    public String espalda() { return espalda; }
    public String cuello() { return cuello; }
    public String cabeza() { return cabeza; }
    public String elitros() { return elitros; }

    public String forSlot(String slot) {
        if (slot == null) return null;
        switch (slot) {
            case "espalda": return espalda;
            case "cuello": return cuello;
            case "cabeza": return cabeza;
            case "elitros": return elitros;
            default: return null;
        }
    }

    public boolean isEmpty() {
        return espalda == null && cuello == null && cabeza == null && elitros == null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Loadout)) return false;
        Loadout other = (Loadout) o;
        return Objects.equals(espalda, other.espalda)
                && Objects.equals(cuello, other.cuello)
                && Objects.equals(cabeza, other.cabeza)
                && Objects.equals(elitros, other.elitros);
    }

    @Override
    public int hashCode() {
        return Objects.hash(espalda, cuello, cabeza, elitros);
    }
}
