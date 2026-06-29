import socket
import struct
import cv2
import numpy as np

def start_receiver(host='0.0.0.0', port=8888):
    # Create a TCP/IP socket
    server_socket = socket.socket(socket.AF_INET, socket.SOCK_STREAM)

    # Bind the socket to the address and port
    try:
        server_socket.bind((host, port))
    except socket.error as e:
        print(f"Bind failed. Error: {e}")
        return

    # Listen for incoming connections
    server_socket.listen(1)
    print(f"Receiver started. Listening on {host}:{port}...")
    print("Press 'q' in the video window to exit.")

    while True:
        # Wait for a connection
        conn, addr = server_socket.accept()
        print(f"Connected by {addr}")

        try:
            while True:
                # 1. Read the length of the JPEG image (4 bytes, Big-Endian)
                size_data = conn.recv(4)
                if not size_data:
                    break

                size = struct.unpack('>I', size_data)[0]

                # 2. Read the image data
                data = b''
                while len(data) < size:
                    packet = conn.recv(size - len(data))
                    if not packet:
                        break
                    data += packet

                if len(data) < size:
                    break

                # 3. Decode JPEG to OpenCV format
                nparr = np.frombuffer(data, np.uint8)
                frame = cv2.imdecode(nparr, cv2.IMREAD_COLOR)

                if frame is not None:
                    # 4. Display the frame
                    cv2.imshow('Android Stream', frame)

                    # Press 'q' to quit
                    if cv2.waitKey(1) & 0xFF == ord('q'):
                        print("Exiting...")
                        return
        except Exception as e:
            print(f"Error during streaming: {e}")
        finally:
            conn.close()
            print(f"Connection with {addr} closed.")
            cv2.destroyAllWindows()

if __name__ == "__main__":
    # You can change the port here if needed
    start_receiver(port=8888)
