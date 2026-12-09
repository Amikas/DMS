package at.fhtw.exception;

public class DuplicateTagException extends RuntimeException {
    public DuplicateTagException(Throwable cause) {
        super("A tag with this name already exists", cause);
    }
}
