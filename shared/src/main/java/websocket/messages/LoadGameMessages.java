package websocket.messages;

import chess.ChessGame;

public class LoadGameMessages extends ServerMessage {
    ChessGame game;

    LoadGameMessages(ChessGame game) {
        super(ServerMessageType.LOAD_GAME);
        this.game = game;
    }


    public ChessGame getGame() {
        return game;
    }
}
