package server.websocket;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import chess.InvalidMoveException;
import com.google.gson.Gson;
import dataaccess.AuthDAO;
import dataaccess.DataAccessException;
import dataaccess.GameDAO;
import io.javalin.websocket.WsCloseContext;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsMessageContext;
import model.AuthData;
import model.GameData;
import org.eclipse.jetty.websocket.api.Session;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

import java.io.IOException;
import java.util.Objects;

public class WebSocketHandler {
    private final AuthDAO authDAO;
    private final GameDAO gameDAO;
    private final ConnectionManager connections = new ConnectionManager();
    private final Gson gson = new Gson();


    public WebSocketHandler(AuthDAO authDAO, GameDAO gameDAO) {
        this.authDAO = authDAO;
        this.gameDAO = gameDAO;
    }


    public void onConnect(WsConnectContext ctx) {
        ctx.enableAutomaticPings();
    }


    public void onClose(WsCloseContext ctx) {
        connections.removeEverywhere(ctx.session);
    }


    public void onMessage(WsMessageContext ctx) {
        Session session = ctx.session;
        try {
            UserGameCommand command = gson.fromJson(ctx.message(), UserGameCommand.class);
            String username = authenticate(command.getAuthToken());
            GameData gameData = findGame(command.getGameID());

            switch (command.getCommandType()) {
                case CONNECT -> connect(session, username, gameData);
                case MAKE_MOVE -> {
                    MakeMoveCommand moveCommand = gson.fromJson(ctx.message(), MakeMoveCommand.class);
                    makeMove(session, username, gameData, moveCommand.getMove());
                }
                case RESIGN -> resign(session, username, gameData);
                case LEAVE -> leave(session, username, gameData);
            }
        } catch (Exception ex) {
            sendError(session, ex.getMessage());
        }
    }


    private void connect(Session session, String username, GameData gameData) throws IOException {
        int gameID = gameData.gameID();
        connections.add(gameID, session);
        connections.send(session, new LoadGameMessage(gameData.game()));

        ChessGame.TeamColor color = colorOf(username, gameData);
        String role = (color == null) ? "an observer" : color.toString().toLowerCase();
        connections.broadcast(gameID, new NotificationMessage(username + " joined the game as " + role), session);
    }


    private void makeMove(Session session, String username, GameData gameData, ChessMove move)
            throws CommandException, InvalidMoveException, DataAccessException, IOException {
        ChessGame game = gameData.game();
        if (game.isGameOver()) {
            throw new CommandException("the game is over, no more moves can be made");
        }
        if (colorOf(username, gameData) == null) {
            throw new CommandException("observers can't make moves");
        }
        if (!username.equals(playerName(game.getTeamTurn(), gameData))) {
            throw new CommandException("it's not your turn");
        }
        if (move == null) {
            throw new CommandException("no move was given");
        }

        game.makeMove(move);
        String status = checkGameStatus(game, gameData);
        gameDAO.updateGame(gameData);

        int gameID = gameData.gameID();
        connections.broadcast(gameID, new LoadGameMessage(game), null);
        connections.broadcast(gameID, new NotificationMessage(username + " moved " + describe(move)), session);
        if (status != null) {
            connections.broadcast(gameID, new NotificationMessage(status), null);
        }
    }


    private void resign(Session session, String username, GameData gameData)
            throws CommandException, DataAccessException, IOException {
        ChessGame game = gameData.game();
        if (colorOf(username, gameData) == null) {
            throw new CommandException("observers can't resign");
        }
        if (game.isGameOver()) {
            throw new CommandException("the game is already over");
        }

        game.setGameOver(true);
        gameDAO.updateGame(gameData);
        connections.broadcast(gameData.gameID(),
                new NotificationMessage(username + " resigned. The game is over."), null);
    }


    private void leave(Session session, String username, GameData gameData)
            throws DataAccessException, IOException {
        int gameID = gameData.gameID();
        ChessGame.TeamColor color = colorOf(username, gameData);

        if (color == ChessGame.TeamColor.WHITE) {
            gameDAO.updateGame(new GameData(gameID, null, gameData.blackUsername(),
                    gameData.gameName(), gameData.game()));
        } else if (color == ChessGame.TeamColor.BLACK) {
            gameDAO.updateGame(new GameData(gameID, gameData.whiteUsername(), null,
                    gameData.gameName(), gameData.game()));
        }

        connections.remove(gameID, session);
        connections.broadcast(gameID, new NotificationMessage(username + " left the game"), session);
    }


    private String checkGameStatus(ChessGame game, GameData gameData) {
        ChessGame.TeamColor opponent = game.getTeamTurn();
        String opponentName = Objects.requireNonNullElse(playerName(opponent, gameData), opponent.toString());

        if (game.isInCheckmate(opponent)) {
            game.setGameOver(true);
            return opponentName + " is in checkmate. Game over!";
        }
        if (game.isInStalemate(opponent)) {
            game.setGameOver(true);
            return "Stalemate. The game is a draw.";
        }
        if (game.isInCheck(opponent)) {
            return opponentName + " is in check.";
        }
        return null;
    }


    private String authenticate(String authToken) throws CommandException, DataAccessException {
        AuthData auth = (authToken == null) ? null : authDAO.getAuth(authToken);
        if (auth == null) {
            throw new CommandException("unauthorized");
        }
        return auth.username();
    }


    private GameData findGame(Integer gameID) throws CommandException, DataAccessException {
        GameData gameData = (gameID == null) ? null : gameDAO.getGame(gameID);
        if (gameData == null) {
            throw new CommandException("game " + gameID + " does not exist");
        }
        return gameData;
    }


    private ChessGame.TeamColor colorOf(String username, GameData gameData) {
        if (username.equals(gameData.whiteUsername())) {
            return ChessGame.TeamColor.WHITE;
        }
        if (username.equals(gameData.blackUsername())) {
            return ChessGame.TeamColor.BLACK;
        }
        return null;
    }


    private String playerName(ChessGame.TeamColor color, GameData gameData) {
        return (color == ChessGame.TeamColor.WHITE) ? gameData.whiteUsername() : gameData.blackUsername();
    }


    private String describe(ChessMove move) {
        String text = squareName(move.getStartPosition()) + " to " + squareName(move.getEndPosition());
        if (move.getPromotionPiece() != null) {
            text += " (promoted to " + move.getPromotionPiece().toString().toLowerCase() + ")";
        }
        return text;
    }


    private String squareName(ChessPosition position) {
        return "" + (char) ('a' + position.getColumn() - 1) + position.getRow();
    }


    private void sendError(Session session, String message) {
        try {
            connections.send(session, new ErrorMessage("Error: " + message));
        } catch (IOException ex) {
            System.err.println("Could not send error message: " + ex.getMessage());
        }
    }


    private static class CommandException extends Exception {
        CommandException(String message) {
            super(message);
        }
    }
}