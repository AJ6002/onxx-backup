import numpy as np
from sklearn.ensemble import IsolationForest
from skl2onnx import to_onnx
from skl2onnx.common.data_types import FloatTensorType
import os

print("Generating dummy machine temperature data...")
# Generate dummy machine temperature values around 70C with some anomalies up to 120C
np.random.seed(42)
normal_data = np.random.normal(loc=70.0, scale=5.0, size=(1000, 1))
anomalies = np.random.uniform(low=100.0, high=130.0, size=(50, 1))
X_train = np.vstack([normal_data, anomalies]).astype(np.float32)

print("Training Isolation Forest anomaly detection model...")
# Match the parameters from the notebook
iforest_model = IsolationForest(n_estimators=300, contamination=0.1, max_samples=700, random_state=42)
iforest_model.fit(X_train)

print("Converting the scikit-learn model to ONNX format...")
# Define the input name as "X" and type as float tensor of shape [None, 1]
initial_type = [('X', FloatTensorType([None, 1]))]
onnx_model = to_onnx(iforest_model, initial_types=initial_type, target_opset={'': 12, 'ai.onnx.ml': 3})

# Create output dir if needed
os.makedirs("x:/TAS/onxx/packages/anomaly-detection-v1", exist_ok=True)
onnx_path = "x:/TAS/onxx/packages/anomaly-detection-v1/anomaly_detection_model.onnx"

print(f"Saving ONNX model to {onnx_path}...")
with open(onnx_path, "wb") as f:
    f.write(onnx_model.SerializeToString())

# Generate corresponding io-map.json
io_map_content = """{
  "inputs": [
    {
      "feature": "X",
      "source": "Test_Reg_1"
    }
  ],
  "outputs": [
    {
      "name": "label",
      "target": "Anomaly_Label"
    },
    {
      "name": "scores",
      "target": "Anomaly_Score"
    }
  ]
}
"""

with open("x:/TAS/onxx/packages/anomaly-detection-v1/io-map.json", "w") as f:
    f.write(io_map_content)

# Generate corresponding manifest.json
manifest_content = """{
  "packageId": "anomaly-detection-v1",
  "version": "1.0.0",
  "modelFile": "anomaly_detection_model.onnx",
  "schemaVersion": "1.0"
}
"""

with open("x:/TAS/onxx/packages/anomaly-detection-v1/manifest.json", "w") as f:
    f.write(manifest_content)

# Generate corresponding runtime-config.yaml
config_content = """model:
  type: anomaly_detection
  framework: scikit-learn
"""

with open("x:/TAS/onxx/packages/anomaly-detection-v1/runtime-config.yaml", "w") as f:
    f.write(config_content)

print("Anomaly detection model package generated successfully at x:/TAS/onxx/packages/anomaly-detection-v1/ !")
