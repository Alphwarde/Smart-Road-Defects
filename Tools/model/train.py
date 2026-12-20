"""Trains a YOLO26 pothole model on a folder made by prepare.py. Needs an NVIDIA GPU.

    python train.py folder/data.yaml results --size s --pixels 640
"""
import argparse

from ultralytics import YOLO

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('data')
    parser.add_argument('results')
    parser.add_argument('--size', default='n', choices='nsmlx', help='bigger is more accurate but slower')
    parser.add_argument('--pixels', type=int, default=640)
    parser.add_argument('--batch', type=int, default=16, help='lower it if the GPU runs out of memory')
    args = parser.parse_args()
    YOLO(f'yolo26{args.size}.pt').train(
        data=args.data, project=args.results, name=f'yolo26{args.size}-{args.pixels}', epochs=100,
        patience=20, imgsz=args.pixels, batch=args.batch,
        workers=1,  # Each one reserves nearly 2 GB of memory, and validation starts twice as many.
    )
