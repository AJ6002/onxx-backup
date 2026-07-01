import zipfile
import xml.etree.ElementTree as ET
import os

docx_path = "WP500 Investigation Document.docx"
txt_path = "WP500_Investigation_Document.txt"

if not os.path.exists(docx_path):
    print(f"Error: {docx_path} not found.")
    exit(1)

try:
    with zipfile.ZipFile(docx_path) as z:
        xml_content = z.read("word/document.xml")
        root = ET.fromstring(xml_content)
        
        # Namespace map
        namespaces = {'w': 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'}
        
        paragraphs = []
        # Find all paragraph elements <w:p>
        for p in root.findall('.//w:p', namespaces):
            texts = []
            # Find all text elements <w:t> within the paragraph
            for t in p.findall('.//w:t', namespaces):
                if t.text:
                    texts.append(t.text)
            paragraphs.append("".join(texts))
            
        text_content = "\n".join(paragraphs)
        with open(txt_path, "w", encoding="utf-8") as f:
            f.write(text_content)
            
        print(f"Successfully extracted text to {txt_path}")
except Exception as e:
    print(f"Error extracting text: {e}")
