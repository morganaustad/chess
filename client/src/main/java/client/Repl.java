package client;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;
import exception.ResponseException;
import model.requestresponse.GameSummary;
import ui.BoardRenderer;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Scanner;
import java.util.Set;

public class Repl implements ServerMessageObserver {
    private static final String PROMPT = ">>> ";

    private final ServerFacade server;
    private final String serverUrl;
    private final Scanner scanner = new Scanner(System.in);
    private String authToken = null;
    private State state = State.SIGNEDOUT;
    private List<GameSummary> games = new ArrayList<>();

    private WebSocketFacade ws = null;
    private Integer currentGameID = null;
    private ChessGame.TeamColor playerColor = null; // null while observing
    private ChessGame currentGame = null;

    public Repl(String serverUrl) {
        this.serverUrl = serverUrl;
        server = new ServerFacade(serverUrl);
    }

    public void run() {
        System.out.println("Welcome to Chess!");
        System.out.println(help());

        var result = "";
        while (!result.equals("quit")) {
            System.out.print(PROMPT);
            String line = scanner.nextLine();

            try {
                result = eval(line);
                System.out.print(result + "\n");
            } catch (Throwable ex) {
                var message = ex.toString();
                System.out.print(message + "\n");
            }
        }
        System.out.println();
    }

    @Override
    public void notify(ServerMessage message) {
        switch (message.getServerMessageType()) {
            case LOAD_GAME -> {
                currentGame = ((LoadGameMessage) message).getGame();
                System.out.print("\n" + drawBoard(null, Set.of()));
            }
            case NOTIFICATION -> System.out.print("\n" + ((NotificationMessage) message).getMessage() + "\n");
            case ERROR -> System.out.print("\n" + ((ErrorMessage) message).getErrorMessage() + "\n");
        }
        System.out.print(PROMPT);
    }

    private String help() {
        return switch (state) {
            case SIGNEDOUT -> """
                   - register <username> <password> <email>
                   - login <username> <password>
                   - help
                   - quit
                   """;
            case SIGNEDIN -> """
                   - logout
                   - createGame <gameName>
                   - listGames
                   - joinGame <game number> <color>
                   - observe <game number>
                   - help
                   - quit
                   """;
            case GAMEPLAY -> """
                   - redraw
                   - move <from> <to> [promotion]  (e.g. move e2 e4, move a7 a8 queen)
                   - highlight <square>            (e.g. highlight e2)
                   - resign
                   - leave
                   - help
                   """;
        };
    }

    private String eval(String input) {
        try {
            String[] tokens = input.split(" ");
            String cmd = (tokens.length > 0) ? tokens[0].toLowerCase() : "help";
            String[] params = Arrays.copyOfRange(tokens, 1, tokens.length);

            return switch (cmd) {
                case "register" -> register(params);
                case "login" -> login(params);
                case "logout" -> logout();
                case "creategame" -> createGame(params);
                case "listgames" -> listGames();
                case "joingame" -> joinGame(params);
                case "observe" -> observeGame(params);
                case "redraw" -> redraw();
                case "move" -> makeMove(params);
                case "highlight" -> highlight(params);
                case "resign" -> resign();
                case "leave" -> leave();
                case "quit" -> "quit";
                default -> help();
            };
        } catch (Exception ex) {
            return ex.getMessage();
        }
    }

    private String register(String... params) throws ResponseException {
        verifyIsState(State.SIGNEDOUT);

        if (params.length >= 3) {
            authToken = server.register(params[0], params[1], params[2]).authToken();
            state = State.SIGNEDIN;
            return "Registered! You are now signed in as: " + params[0];
        }
        throw new ResponseException(ResponseException.Code.ClientError, "Expected: <username> <password> <email>");
    }

    private String login(String... params) throws ResponseException {
        verifyIsState(State.SIGNEDOUT);

        if (params.length >= 2) {
            authToken = server.login(params[0], params[1]).authToken();
            state = State.SIGNEDIN;
            return "You are now signed in as: " + params[0];
        }
        throw new ResponseException(ResponseException.Code.ClientError, "Expected: <username> <password>");
    }

    private String logout() throws ResponseException {
        verifyIsState(State.SIGNEDIN);

        server.logout(authToken);
        state = State.SIGNEDOUT;
        authToken = null;
        games = new ArrayList<>();
        return "You are now signed out.";
    }

    private String createGame(String... params) throws ResponseException {
        verifyIsState(State.SIGNEDIN);

        if (params.length >= 1) {
            String gameName = String.join(" ", params);
            server.createGame(gameName, authToken);
            return "Game created: " + gameName;
        }
        throw new ResponseException(ResponseException.Code.ClientError, "Expected: <gameName>");
    }

    private String listGames() throws ResponseException {
        verifyIsState(State.SIGNEDIN);

        games = new ArrayList<>(server.listGames(authToken).games());
        if (games.isEmpty()) {
            return "No games yet. Create one with: createGame <gameName>";
        }

        StringBuilder result = new StringBuilder();
        for (int i = 0; i < games.size(); i++) {
            GameSummary game = games.get(i);
            String white = game.whiteUsername() == null ? "<open>" : game.whiteUsername();
            String black = game.blackUsername() == null ? "<open>" : game.blackUsername();
            result.append(
                    String.format(
                            "%d] %s White: %s Black: %s\n",
                            i + 1,
                            game.gameName(),
                            white,
                            black
                    )
            );
        }

        return result.toString();
    }

    private GameSummary gameFromListNumber(String input) throws ResponseException {
        int num;

        try {
            num = Integer.parseInt(input);
        } catch (NumberFormatException e) {
            throw new ResponseException(ResponseException.Code.ClientError, "Game number must be a number.");
        }

        if (games.isEmpty()) {
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "Games not found. Try running listGames to refresh the feed."
            );
        }

        if (num < 1 || num > games.size()) {
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "No game " + num + ". Pick 1-" + games.size());
        }

        return games.get(num - 1);
    }

    private String joinGame(String... params) throws ResponseException {
        verifyIsState(State.SIGNEDIN);

        if (params.length != 2) {
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "Expected: <game number> <WHITE|BLACK>"
            );
        }

        GameSummary game = gameFromListNumber(params[0]);
        ChessGame.TeamColor color;

        if (params[1].equalsIgnoreCase("white")) {
            color = ChessGame.TeamColor.WHITE;
        } else if (params[1].equalsIgnoreCase("black")) {
            color = ChessGame.TeamColor.BLACK;
        } else {
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "Team color must be WHITE or BLACK");
        }

        server.joinGame(color, game.gameID(), authToken);
        enterGame(game.gameID(), color);
        return "Joined " + game.gameName() + " as " + color + ".";
    }

    private String observeGame(String... params) throws ResponseException {
        verifyIsState(State.SIGNEDIN);

        if (params.length != 1) {
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "Expected: <game number>"
            );
        }

        GameSummary game = gameFromListNumber(params[0]);
        enterGame(game.gameID(), null);
        return "Observing " + game.gameName() + ".";
    }

    private void enterGame(int gameID, ChessGame.TeamColor color) throws ResponseException {
        ws = new WebSocketFacade(serverUrl, this);
        currentGameID = gameID;
        playerColor = color;
        state = State.GAMEPLAY;
        ws.connect(authToken, gameID);
    }

    private String redraw() throws ResponseException {
        verifyIsState(State.GAMEPLAY);
        verifyGameLoaded();
        return drawBoard(null, Set.of());
    }

    private String makeMove(String... params) throws ResponseException {
        verifyIsState(State.GAMEPLAY);

        if (playerColor == null) {
            throw new ResponseException(ResponseException.Code.ClientError, "Observers can't make moves.");
        }
        if (params.length < 2 || params.length > 3) {
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "Expected: <from> <to> [promotion]  e.g. move e2 e4"
            );
        }

        ChessPosition start = parsePosition(params[0]);
        ChessPosition end = parsePosition(params[1]);
        ChessPiece.PieceType promotion = (params.length == 3) ? parsePromotion(params[2]) : null;

        ws.makeMove(authToken, currentGameID, new ChessMove(start, end, promotion));
        return "";
    }

    private String highlight(String... params) throws ResponseException {
        verifyIsState(State.GAMEPLAY);
        verifyGameLoaded();

        if (params.length != 1) {
            throw new ResponseException(ResponseException.Code.ClientError, "Expected: <square>  e.g. highlight e2");
        }

        ChessPosition position = parsePosition(params[0]);
        Collection<ChessMove> moves = currentGame.validMoves(position);
        if (moves == null) {
            throw new ResponseException(ResponseException.Code.ClientError, "There's no piece on " + params[0] + ".");
        }

        Set<ChessPosition> targets = new HashSet<>();
        for (ChessMove move : moves) {
            targets.add(move.getEndPosition());
        }
        return drawBoard(position, targets);
    }

    private String resign() throws ResponseException {
        verifyIsState(State.GAMEPLAY);

        if (playerColor == null) {
            throw new ResponseException(ResponseException.Code.ClientError, "Observers can't resign.");
        }

        System.out.print("Are you sure you want to resign? (yes/no): ");
        String answer = scanner.nextLine().trim().toLowerCase();
        if (!answer.equals("yes") && !answer.equals("y")) {
            return "Resign cancelled.";
        }

        ws.resign(authToken, currentGameID);
        return "";
    }

    private String leave() throws ResponseException {
        verifyIsState(State.GAMEPLAY);

        ws.leave(authToken, currentGameID);
        ws = null;
        currentGameID = null;
        playerColor = null;
        currentGame = null;
        state = State.SIGNEDIN;
        return "You left the game.";
    }

    private String drawBoard(ChessPosition selected, Collection<ChessPosition> highlights) {
        return BoardRenderer.render(currentGame.getBoard(), playerColor, selected, highlights);
    }

    private ChessPosition parsePosition(String input) throws ResponseException {
        String square = input.toLowerCase();
        if (square.length() != 2
                || square.charAt(0) < 'a' || square.charAt(0) > 'h'
                || square.charAt(1) < '1' || square.charAt(1) > '8') {
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "Squares look like e2: a letter a-h, then a number 1-8."
            );
        }

        int col = square.charAt(0) - 'a' + 1;
        int row = square.charAt(1) - '0';
        return new ChessPosition(row, col);
    }

    private ChessPiece.PieceType parsePromotion(String input) throws ResponseException {
        String error = "Promotion piece must be queen, rook, bishop, or knight.";
        ChessPiece.PieceType type;
        try {
            type = ChessPiece.PieceType.valueOf(input.toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ResponseException(ResponseException.Code.ClientError, error);
        }

        if (type == ChessPiece.PieceType.KING || type == ChessPiece.PieceType.PAWN) {
            throw new ResponseException(ResponseException.Code.ClientError, error);
        }
        return type;
    }

    private void verifyGameLoaded() throws ResponseException {
        if (currentGame == null) {
            throw new ResponseException(ResponseException.Code.ClientError, "The board hasn't loaded yet.");
        }
    }

    private void verifyIsState(State state) throws ResponseException {
        if (!this.state.equals(state)) {
            String stateMessage = switch (state) {
                case SIGNEDOUT -> "sign out";
                case SIGNEDIN -> "be signed in and not in a game";
                case GAMEPLAY -> "be in a game";
            };
            throw new ResponseException(
                    ResponseException.Code.ClientError,
                    "You must " + stateMessage + " to run this command."
            );
        }
    }
}