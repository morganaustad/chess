package client;

import chess.ChessMove;
import com.google.gson.Gson;
import exception.ResponseException;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletionStage;

public class WebSocketFacade implements WebSocket.Listener {
    private final Gson gson = new Gson();
    private final ServerMessageObserver observer;
    private final StringBuilder partialMessage = new StringBuilder();
    private final WebSocket socket;


    public WebSocketFacade(String serverUrl, ServerMessageObserver observer) throws ResponseException {
        this.observer = observer;
        try {
            URI uri = URI.create(serverUrl.replaceFirst("^http", "ws") + "/ws");
            socket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(uri, this).join();
        } catch (Exception ex) {
            throw new ResponseException(ResponseException.Code.ServerError,
                    "Couldn't connect to the game server: " + ex.getMessage());
        }
    }


    public void connect(String authToken, int gameID) throws ResponseException {
        send(new UserGameCommand(UserGameCommand.CommandType.CONNECT, authToken, gameID));
    }


    public void makeMove(String authToken, int gameID, ChessMove move) throws ResponseException {
        send(new MakeMoveCommand(authToken, gameID, move));
    }


    public void resign(String authToken, int gameID) throws ResponseException {
        send(new UserGameCommand(UserGameCommand.CommandType.RESIGN, authToken, gameID));
    }


    public void leave(String authToken, int gameID) throws ResponseException {
        send(new UserGameCommand(UserGameCommand.CommandType.LEAVE, authToken, gameID));
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "left game");
    }


    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partialMessage.append(data);
        if (last) {
            handleMessage(partialMessage.toString());
            partialMessage.setLength(0);
        }
        webSocket.request(1);
        return null;
    }


    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        observer.notify(new ErrorMessage("Error: lost connection to the game server: " + error.getMessage()));
    }


    private void handleMessage(String json) {
        ServerMessage base = gson.fromJson(json, ServerMessage.class);
        ServerMessage message = switch (base.getServerMessageType()) {
            case LOAD_GAME -> gson.fromJson(json, LoadGameMessage.class);
            case ERROR -> gson.fromJson(json, ErrorMessage.class);
            case NOTIFICATION -> gson.fromJson(json, NotificationMessage.class);
        };
        observer.notify(message);
    }


    private void send(UserGameCommand command) throws ResponseException {
        try {
            socket.sendText(gson.toJson(command), true).join();
        } catch (Exception ex) {
            throw new ResponseException(ResponseException.Code.ServerError,
                    "Couldn't reach the game server: " + ex.getMessage());
        }
    }
}