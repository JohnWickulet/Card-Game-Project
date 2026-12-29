// This file contains material supporting section 3.7 of the textbook:
// "Object Oriented Software Engineering" and is issued under the open-source
// license found at www.lloseng.com 

package ClientServer.client;

import ClientServer.ocsf.client.*;
import ClientServer.common.*;
import java.io.*;

/**
 * This class overrides some of the methods defined in the abstract
 * superclass in order to give more functionality to the client.
 *
 * @author Dr Timothy C. Lethbridge
 * @author Dr Robert Lagani&egrave;
 * @author Fran&ccedil;ois B&eacute;langer
 * @version July 2000
 */
public class ChatClient extends AbstractClient
{
  //Instance variables **********************************************
  
  /**
   * The interface type variable.  It allows the implementation of 
   * the display method in the client.
   */
  ChatIF clientUI;

  String username;

  
  //Constructors ****************************************************
  
  /**
   * Constructs an instance of the chat client.
   *
   * @param host The server to connect to.
   * @param port The port number to connect on.
   * @param clientUI The interface type variable.
   */
  
  public ChatClient(String host, int port, ChatIF clientUI, String username)
    throws IOException 
  {
      super(host, port);
      this.clientUI = clientUI;
      this.username = (username == null || username.isBlank()) ? "Guest" : username.trim();
      openConnection();
  }

  
  //Instance methods ************************************************
    
  /**
   * This method handles all data that comes in from the server.
   *
   * @param msg The message from the server.
   */
  public void handleMessageFromServer(Object msg) 
  {
    String text = msg.toString();
    if (text.startsWith("#STATE ") || text.startsWith("#PROMPT ") || text.startsWith("#ATTACK ")) {
        return; // structured snapshots for GUI clients; keep console chat readable
    }
    clientUI.display(text);
  }

  /**
   * This method handles all data coming from the UI            
   *
   * @param message The message from the UI.    
   */
  public void handleMessageFromClientUI(String message)
  {
      if (message.startsWith("#quit")) {
          quit();
      } else if (message.startsWith("#logoff")) {
          try {
              closeConnection();
              clientUI.display("Successfully left server.");
          } catch (IOException e) {
              clientUI.display("Could not close connection. Terminating client.");
              quit();
          }
      } else if (message.startsWith("#sethost ")) {
          if (isConnected())
              clientUI.display("Client is currently connected. First, disconnect.");
          else {
              String newHost = message.substring(9);
              setHost(newHost);
          }
      } else if (message.startsWith("#setport ")) {
          if (isConnected())
              clientUI.display("Client is currently connected. First, disconnect.");
          else {
              try {
                  int newPort = Integer.parseInt(message.substring(9));
                  setPort(newPort);
              } catch (NumberFormatException e) {
                  clientUI.display("Port value must be numerical.");
              }
          }
      } else if (message.startsWith("#login")) {
          try {
              openConnection();
          } catch (IOException e) {
              clientUI.display("Error: Can't setup connection!");
          }
      } else if (message.startsWith("#gethost")) {
          clientUI.display(getHost());
      } else if (message.startsWith("#getport")) {
          clientUI.display(Integer.toString(getPort()));
      } else {
          try {
              sendToServer(message);
          } catch (IOException e) {
              clientUI.display("Could not send message to server.  Terminating client.");
              quit();
          }
      }
  }
  
  /**
   * This method terminates the client.
   */
  public void quit()
  {
    try
    {
      closeConnection();
    }
    catch(IOException e) {}
    System.exit(0);
  }

  @Override
  final protected void connectionException(Exception exception)
  {
      clientUI.display("Connection terminated; I'm sorry listener");
      quit();
  }

  @Override
  final protected void connectionEstablished() {
      try {
          sendToServer("#Username=" + username);
      } catch (IOException e) {
          clientUI.display("Could not send username to server.");
      }
  }
}
//End of ChatClient class
