import socket
import struct
import tempfile
import threading
import unittest
import zlib
from pathlib import Path
from remote_capture import Receiver,CaptureHandler,frame_info

def frame(ts):
    data=struct.pack("<4sIIQ",b"TR10",4,2,ts)+bytes(range(10))
    return data+struct.pack("<I",zlib.crc32(data))

class TransportTest(unittest.TestCase):
    def test_crc_and_timestamp(self):
        data=frame(123)
        self.assertEqual(frame_info(data),(4,2,123))
        damaged=bytearray(data);damaged[21]^=1
        with self.assertRaises(ValueError):frame_info(damaged)
    def test_capture_and_interruption(self):
        with tempfile.TemporaryDirectory() as output:
            server=Receiver(("127.0.0.1",0),CaptureHandler)
            server.token="testing";server.directory=Path(output);server.reserve=0
            thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
            try:
                payload=frame(123)
                with socket.create_connection(server.server_address) as peer:
                    peer.sendall(b"testing RAW TurtleCam_1 {}\n")
                    self.assertEqual(peer.recv(1),b"\x01")
                    peer.sendall(struct.pack(">I",len(payload))+payload)
                    self.assertEqual(peer.recv(1),b"\x01")
                    peer.sendall(struct.pack(">I",0))
                    self.assertEqual(struct.unpack(">q",peer.makefile("rb").read(8))[0],1)
                self.assertEqual((Path(output)/"TurtleCam_1.traw").read_bytes(),payload)
                with socket.create_connection(server.server_address) as peer:
                    peer.sendall(b"testing RAW TurtleCam_2 {}\n")
                    self.assertEqual(peer.recv(1),b"\x01")
                    peer.sendall(struct.pack(">I",len(payload))+payload)
                    self.assertEqual(peer.recv(1),b"\x01")
                    peer.sendall(struct.pack(">I",len(payload))+payload[:12])
                    peer.shutdown(socket.SHUT_WR)
                    self.assertEqual(struct.unpack(">q",peer.makefile("rb").read(8))[0],-1)
                self.assertEqual((Path(output)/"TurtleCam_2.traw.partial").read_bytes(),payload)
            finally:server.shutdown();server.server_close();thread.join()

if __name__=="__main__":unittest.main()
