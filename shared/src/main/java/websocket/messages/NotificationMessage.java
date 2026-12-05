package websocket.messages;

public class NotificationMessage extends ServerMessage {
    String message;

    NotificationMessage(String message) {
        super(ServerMessageType.NOTIFICATION);
        this.message = message;
    }

    // #adjustThisIsh
    // #now
}
