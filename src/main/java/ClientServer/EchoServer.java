package ClientServer;// This file contains material supporting section 3.7 of the textbook:
// "Object Oriented Software Engineering" and is issued under the open-source
// license found at www.lloseng.com 

import java.io.*;
import java.util.concurrent.ConcurrentHashMap;

import ClientServer.ocsf.server.*;
import MatchManagement.MatchManager;
import MatchManagement.MatchManager.*;

/**
 * This class overrides some of the methods in the abstract 
 * superclass in order to give more functionality to the server.
 *
 * @author Dr Timothy C. Lethbridge
 * @author Dr Robert Lagani&egrave;re
 * @author Fran&ccedil;ois B&eacute;langer
 * @author Paul Holden
 * @version July 2000
 */
public class EchoServer extends AbstractServer implements MatchTransport
{
  //Class variables *************************************************
  
  /**
   * The default port to listen on.
   */
  final public static int DEFAULT_PORT = 5555;

  private volatile boolean isClosed = true;

  private final ConcurrentHashMap<String, ConnectionToClient> clientsByName = new ConcurrentHashMap<>();

  private MatchManager manager;

  //Constructors ****************************************************
  
  /**
   * Constructs an instance of the echo server.
   *
   * @param port The port number to connect on.
   */
  public EchoServer(int port) 
  {
      super(port);
      this.manager = new MatchManager(this);
  }

  
  //Instance methods ************************************************
  
  /**
   * This method handles any messages received from the client.
   *
   * This is going to probably be changed for the UI?
   * @param msg The message received from the client.
   * @param client The connection from which the message originated.
   */
  @Override
  public synchronized void handleMessageFromClient(Object msg, ConnectionToClient client) {
      if (!(msg instanceof String actualMsg)) {
          return;
      }

      if (actualMsg.startsWith("#Username=")) {
          if (client.getInfo("username") != null) {
              sendSafely(client,"Username is already set.");
              return;
          }
          String requestedName = actualMsg.substring(10).trim();
          if (requestedName.isEmpty()) {
              sendSafely(client,"Username cannot be empty");
              return;
          }
          if (clientsByName.putIfAbsent(requestedName.toLowerCase(), client) != null) {
              try {
                  sendSafely(client,"Username '" + requestedName + "' is already taken.");
                  client.close();
              } catch (IOException ignored) {}
              return;
          }
          client.setInfo("username", requestedName);
          System.out.println("User " + requestedName + " connected");
          this.sendToAll(requestedName + " joined.");
          manager.submitEvent(new MatchEvent.PlayerJoined(requestedName));
          return;
      }

      Object stored = client.getInfo("username");
      if (!(stored instanceof String sender)) {
          return; // ignore messages before #Username= completes
      }

      if (actualMsg.startsWith("#deck ")) {
          try {
              int deckId = Integer.parseInt(actualMsg.substring(6).trim());
              manager.submitEvent(new MatchEvent.SelectDeck(sender, deckId));
          } catch (NumberFormatException e) {
              sendSafely(client, "LOBBY: Usage is '#deck <deckId>'.");
          }
          return;
      }
      if (actualMsg.equalsIgnoreCase("#ready")) {
          manager.submitEvent(new MatchEvent.SetReady(sender, true));
          return;
      }
      if (actualMsg.equalsIgnoreCase("#unready")) {
          manager.submitEvent(new MatchEvent.SetReady(sender, false));
          return;
      }

      if (actualMsg.trim().equalsIgnoreCase("#target")) {
          manager.submitTargetChoice(sender, "");
          return;
      }
      if (actualMsg.startsWith("#target ")) {
          manager.submitTargetChoice(sender, actualMsg.substring(8));
          return;
      }
      if (actualMsg.trim().equalsIgnoreCase("#skip")) {
          manager.submitTargetChoice(sender, "skip");
          return;
      }

      String trimmedMsg = actualMsg.trim();
      if (trimmedMsg.equalsIgnoreCase("#mulligan")) {
          manager.submitEvent(new MatchEvent.MulliganDecision(sender, true));
          return;
      }
      if (trimmedMsg.equalsIgnoreCase("#keep")) {
          manager.submitEvent(new MatchEvent.MulliganDecision(sender, false));
          return;
      }
      if (trimmedMsg.equalsIgnoreCase("#resource")) {
          manager.submitEvent(new MatchEvent.ResourceOpeningCards(sender, ""));
          return;
      }
      if (trimmedMsg.length() > 10 && trimmedMsg.substring(0, 10).equalsIgnoreCase("#resource ")) {
          manager.submitEvent(new MatchEvent.ResourceOpeningCards(sender, trimmedMsg.substring(10)));
          return;
      }

      if (trimmedMsg.equalsIgnoreCase("#action")) {
          sendSafely(client, "ACTION: Usage is '#action <1-5>'.");
          return;
      }
      if (trimmedMsg.length() > 8 && trimmedMsg.substring(0, 8).equalsIgnoreCase("#action ")) {
          TurnAction action = parseTurnAction(trimmedMsg.substring(8).trim());
          if (action == null) {
              sendSafely(client,
                      "ACTION: Invalid action. Use '#action <1-5>' (1=play, 2=attack, 3=use, 4=pass, 5=initiative).");
              return;
          }
          manager.submitEvent(new MatchEvent.ChooseAction(sender, action));
          return;
      }
      if (trimmedMsg.equalsIgnoreCase("#endturn") || trimmedMsg.equalsIgnoreCase("#pass")) {
          manager.submitEvent(new MatchEvent.ChooseAction(sender, TurnAction.PASS));
          return;
      }

      System.out.println("Message received: " + actualMsg + " from " + sender);
      this.sendToAll(sender + ": " + actualMsg);
  }

  public void handleMessageFromServerUI(String msg)
  {
    if (msg.startsWith("#quit")) {
        System.exit(0);
    } else if (msg.startsWith("#stop")) {
        this.stopListening();
    } else if (msg.startsWith("#start")) {
        if (this.isListening())
            System.out.println("Server already listening.");
        else
            try {
                this.listen();
            } catch (IOException e) {
                System.out.println("Error in setting up server; terminating.");
                System.exit(    0);
            }
    } else if (msg.startsWith("#close")) {
        try {
            this.close();
        } catch (IOException e) {
            System.out.println("Error in closing server; terminating.");
            System.exit(0);
        }
    } else if (msg.startsWith("#setport ")) {
        if (!isClosed)
            System.out.println("Cannot set port while listening");
        else
            try {
                int newPort = Integer.parseInt(msg.substring(9));
                this.setPort(newPort);
            } catch (NumberFormatException e) {
                System.out.println("Port must be a numerical value");
            }
    } else if (msg.startsWith("#getport"))
        System.out.println(this.getPort());
  }

  // Helper function for the turn actions
    private TurnAction parseTurnAction(String raw) {
        return switch (raw.toLowerCase()) {
            case "1", "play", "play_card" -> TurnAction.PLAY_CARD;
            case "2", "attack" -> TurnAction.ATTACK;
            case "3", "use", "use_ability", "ability" -> TurnAction.USE_ABILITY;
            case "4", "pass", "endturn" -> TurnAction.PASS;
            case "5", "initiative", "take_initiative" -> TurnAction.TAKE_INITIATIVE;
            default -> null;
        };
    }

    @Override
    protected void serverStopped()
    {
        System.out.println
                ("Server has stopped listening for connections.");
    }

  /**
   * This method overrides the one in the superclass.  Called
   * when the server starts listening for connections.
   */
  @Override
  protected void serverStarted() {
      isClosed = false;
      manager.start();
      System.out.println("Server listening for connections on port " + getPort());
  }

    @Override
    protected void serverClosed() {
        isClosed = true;
        manager.stop();
        System.out.println("Server has fully closed");
    }

    @Override
    public void sendToPlayer(String username, Object msg) {
        if (username == null) {
            return;
        }
        ConnectionToClient client = clientsByName.get(username.toLowerCase());
        if (client != null) {
            sendSafely(client, msg);
        }
    }

    @Override
    public void sendToAll(Object msg) {
        for (ConnectionToClient client : clientsByName.values()) {
            sendSafely(client, msg);
        }
    }

    @Override
    public void sendToAllClients(Object msg) {
        sendToAll(msg);
    }

    private void sendSafely(ConnectionToClient client, Object msg) {
        synchronized (client) {
            try {
                client.sendToClient(msg);
            } catch (IOException e) {
                System.out.println("Failed to send message to " + client.getInfo("username"));
            }
        }
    }
  
  //Class methods ***************************************************
  
  /**
   * This method is responsible for the creation of 
   * the server instance (there is no UI in this phase).
   *
   * @param args [0] The port number to listen on.  Defaults to 5555
   *          if no argument is entered.
   */
  public static void main(String[] args) 
  {
    int port = 0; //Port to listen on

    try
    {
      port = Integer.parseInt(args[0]); //Get port from command line
    }
    catch(Throwable t)
    {
      port = DEFAULT_PORT; //Set port to 5555
    }
	
    EchoServer sv = new EchoServer(port);
    
    try 
    {
      sv.listen(); //Start listening for connections
    } 
    catch (Exception ex) 
    {
      System.out.println("ERROR - Could not listen for clients!");
    }

    ServerConsole console = new ServerConsole(sv);
    console.accept();
  }

    @Override
    synchronized protected void clientDisconnected(ConnectionToClient client) {
        Object stored = client.getInfo("username");
        if (stored instanceof String name && clientsByName.remove(name.toLowerCase(), client)) {
            System.out.println("User " + name + " disconnected");
            this.sendToAll(name + " left.");
            manager.cancelPendingTarget(name);
            manager.submitEvent(new MatchEvent.PlayerLeft(name));
        }
    }

    @Override
    synchronized protected void clientException(ConnectionToClient client, Throwable exception) {
        Object stored = client.getInfo("username");
        if (stored instanceof String name && clientsByName.remove(name.toLowerCase(), client)) {
            System.out.println("User " + name + " disconnected");
            this.sendToAll(name + " left.");
            manager.cancelPendingTarget(name);
            manager.submitEvent(new MatchEvent.PlayerLeft(name));
        }
    }

}
//End of EchoServer class
