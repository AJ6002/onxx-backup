import os
import zipfile
import hashlib
import boto3
from botocore.exceptions import NoCredentialsError

# ==============================================================================
# CONFIGURATION
# ==============================================================================
# TODO: Change this to the exact name of the S3 bucket you created in AWS
BUCKET_NAME = "iconnex-edge-packages-akshay" 

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PACKAGE_DIR = os.path.abspath(os.path.join(SCRIPT_DIR, "../packages/motor-power-v1"))
ZIP_FILE_PATH = os.path.abspath(os.path.join(SCRIPT_DIR, "../packages/motor-power-v1.0.0.zip"))
S3_KEY = "packages/motor-power-v1.0.0.zip"

def calculate_sha256(file_path):
    """Calculate SHA256 checksum of a file."""
    sha256_hash = hashlib.sha256()
    with open(file_path, "rb") as f:
        for byte_block in iter(lambda: f.read(4096), b""):
            sha256_hash.update(byte_block)
    return sha256_hash.hexdigest()

def zip_package(folder_path, zip_path):
    """Compress the package folder into a single ZIP archive."""
    print(f"Creating ZIP archive of {folder_path}...")
    
    # Check if folder exists
    if not os.path.exists(folder_path):
        raise FileNotFoundError(f"Package folder '{folder_path}' does not exist.")
        
    with zipfile.ZipFile(zip_path, 'w', zipfile.ZIP_DEFLATED) as zipf:
        for root, dirs, files in os.walk(folder_path):
            for file in files:
                # Resolve paths relative to the folder root
                file_path = os.path.join(root, file)
                arcname = os.path.relpath(file_path, folder_path)
                zipf.write(file_path, arcname)
                print(f"  Added: {arcname}")
    print(f"ZIP package created successfully at: {zip_path}")

def upload_and_sign():
    # 1. Zip package files
    try:
        zip_package(PACKAGE_DIR, ZIP_FILE_PATH)
    except Exception as e:
        print(f"Error zipping package: {e}")
        return

    # 2. Compute ZIP checksum
    zip_checksum = calculate_sha256(ZIP_FILE_PATH)
    print(f"ZIP Checksum (SHA256): {zip_checksum}")

    # Write the checksum to a separate metadata sidecar locally
    checksum_path = f"{ZIP_FILE_PATH}.sha256"
    with open(checksum_path, "w") as f:
        f.write(zip_checksum)
    print(f"Saved ZIP checksum metadata to: {checksum_path}")

    # 3. Upload to AWS S3
    s3_client = boto3.client('s3')
    
    try:
        print(f"\nUploading zip package to S3 bucket '{BUCKET_NAME}'...")
        s3_client.upload_file(ZIP_FILE_PATH, BUCKET_NAME, S3_KEY)
        print("Upload completed successfully!")
        
        # Upload the checksum file too
        s3_client.upload_file(checksum_path, BUCKET_NAME, f"{S3_KEY}.sha256")
        print("Upload of metadata checksum completed successfully!")

        # 4. Generate 15-minute Presigned URL
        print("\nGenerating temporary presigned download URL...")
        presigned_url = s3_client.generate_presigned_url(
            'get_object',
            Params={'Bucket': BUCKET_NAME, 'Key': S3_KEY},
            ExpiresIn=900  # valid for 15 minutes (900 seconds)
        )
        
        print("\n" + "="*80)
        print("UPLOAD PARITY METADATA:")
        print(f"Bucket:         {BUCKET_NAME}")
        print(f"Package Key:    {S3_KEY}")
        print(f"Zip Checksum:   {zip_checksum}")
        print("\nPRESIGNED DOWNLOAD URL (Copy and paste in browser or download tool):")
        print(presigned_url)
        print("="*80)

    except FileNotFoundError:
        print("Error: The local ZIP file was not found.")
    except NoCredentialsError:
        print("\nCRITICAL ERROR: AWS credentials not found!")
        print("Please configure your keys using the terminal command: aws configure")
    except Exception as e:
        print(f"\nError occurred during S3 upload/signing: {e}")

if __name__ == "__main__":
    upload_and_sign()
