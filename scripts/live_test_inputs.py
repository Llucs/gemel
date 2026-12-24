#!/usr/bin/env python3
"""Create real, synthetic attachment files for the optional JVM live format test."""
import argparse
from pathlib import Path

from docx import Document
from openpyxl import Workbook
from PIL import Image
from pptx import Presentation
from pptx.util import Inches


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('directory', type=Path)
    out = parser.parse_args().directory
    out.mkdir(parents=True, exist_ok=True)

    doc = Document()
    doc.add_paragraph('Marcador no documento: 49136.')
    doc.save(out / 'document.docx')

    book = Workbook()
    book.active['A1'] = 'Marcador na planilha'
    book.active['B1'] = 82751
    book.save(out / 'sheet.xlsx')

    deck = Presentation()
    slide = deck.slides.add_slide(deck.slide_layouts[6])
    box = slide.shapes.add_textbox(Inches(1), Inches(1), Inches(7), Inches(1))
    box.text = 'Marcador no slide: 36289.'
    deck.save(out / 'slides.pptx')

    Image.new('RGB', (96, 96), (230, 18, 23)).save(out / 'image-4.gif')
    Image.new('RGB', (96, 96), (10, 38, 240)).save(out / 'image-5.webp', lossless=True)
    print('Created five synthetic inputs:', out)


if __name__ == '__main__':
    main()
