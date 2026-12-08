package websocket.messages;

public class ErrorMessage extends ServerMessage {
    String errorMessage;

    ErrorMessage(String errorMessage) {
        super(ServerMessageType.ERROR);
        this.errorMessage = errorMessage;
    }


    public String geetErrorMessage() {
        return errorMessage;
    }
}
