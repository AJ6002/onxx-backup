// Mock AI ConneX Dashboard Client JavaScript
const CONTROL_PLANE_API = '/api/v1';
const EDGE_RUNTIME_API = 'http://localhost:8081/api/v1';

// Global state cache
let selectedModelId = null;
let activeDeploymentRefId = null;
let lastKnownStates = {}; // Cache to track progress before failure

// Initialize
document.addEventListener('DOMContentLoaded', () => {
    loadModelCatalog();
    startPolling();
});

// 1. Fetch available models from backend catalog
async function loadModelCatalog() {
    try {
        const response = await fetch(`${CONTROL_PLANE_API}/models`);
        if (!response.ok) throw new Error('Failed to fetch models');
        const models = await response.json();
        
        // Update catalog count display
        const catalogCountDisplay = document.getElementById('catalog-count-display');
        if (catalogCountDisplay) {
            catalogCountDisplay.innerText = `${models.length} Package${models.length === 1 ? '' : 's'}`;
        }

        const container = document.getElementById('model-catalog-container');
        container.innerHTML = '';
        
        models.forEach(model => {
            const card = document.createElement('div');
            card.className = 'model-card';
            card.innerHTML = `
                <div class="model-info">
                    <h3>${model.name}</h3>
                    <p class="model-desc">${model.description}</p>
                    <div class="model-meta">
                        <span>ID: ${model.modelId}</span>
                        <span>v${model.version}</span>
                    </div>
                </div>
                <button class="btn-deploy" onclick="deployModel('${model.modelId}')">Deploy</button>
            `;
            container.appendChild(card);
        });
    } catch (err) {
        console.error(err);
        document.getElementById('model-catalog-container').innerHTML = 
            `<div class="loading-state">Error loading model catalog.</div>`;
    }
}

// 2. Trigger deployment flow (Control Plane ➔ Execution Plane)
async function deployModel(modelId) {
    const confirmed = confirm(
        `Warning: WP500 is a Single Active Model runtime.\n\n` +
        `Deploying model "${modelId}" will gracefully unload the currently active model, ` +
        `reclaim JNI memory resources, and load the new model.\n\n` +
        `Are you sure you want to proceed?`
    );
    if (!confirmed) {
        return;
    }

    try {
        console.log(`[DASHBOARD] Select ${modelId} ➔ Create Deployment on Control Plane`);
        
        // Step A: Request Mock Control Plane to register a new deployment metadata record
        const deployResponse = await fetch(`${CONTROL_PLANE_API}/deployments`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ modelId })
        });
        
        if (!deployResponse.ok) throw new Error('Control plane deployment creation failed');
        const deployData = await deployResponse.json();
        const refId = deployData.deploymentRefId;
        activeDeploymentRefId = refId;
        
        console.log(`[DASHBOARD] Control Plane generated: ${refId}. Waiting for WP500 polling client to pull deployment...`);
        
        // Instant refresh update
        pollUpdates();
    } catch (err) {
        console.error(err);
        alert(`Deployment trigger failed: ${err.message}`);
    }
}

// 3. Polling update schedules
function startPolling() {
    pollUpdates();
    setInterval(pollUpdates, 2000);
}

async function pollUpdates() {
    try {
        // Fetch devices registry
        const registryRes = await fetch(`${CONTROL_PLANE_API}/internal/registry`);
        const registry = registryRes.ok ? await registryRes.json() : {};

        // Fetch heartbeats
        const heartbeatRes = await fetch(`${CONTROL_PLANE_API}/internal/heartbeats`);
        const heartbeats = heartbeatRes.ok ? await heartbeatRes.json() : {};

        // Fetch deployments status log
        const statusRes = await fetch(`${CONTROL_PLANE_API}/internal/deployments/status`);
        const statusLogs = statusRes.ok ? await statusRes.json() : {};

        // Fetch deployments manifests registry
        const deploymentsRes = await fetch(`${CONTROL_PLANE_API}/internal/deployments`);
        const deployments = deploymentsRes.ok ? await deploymentsRes.json() : {};

        updateNodeMonitor(registry, heartbeats);
        updateDeploymentHistory(statusLogs, deployments);
        updatePipelineProgress(statusLogs);
    } catch (err) {
        console.warn('Polling error:', err);
    }
}

// 4. Update Node Metrics display
function updateNodeMonitor(registry, heartbeats) {
    const devices = Object.keys(registry);
    const pill = document.getElementById('runtime-status-pill');
    
    if (devices.length === 0) {
        pill.className = 'status-pill offline';
        pill.querySelector('.status-label').innerText = 'OFFLINE';
        document.getElementById('node-id').innerText = '-';
        document.getElementById('node-state').innerText = '-';
        document.getElementById('node-active-model').innerText = '-';
        document.getElementById('node-memory').innerText = '-';
        document.getElementById('node-cpu').innerText = '-';
        document.getElementById('node-heartbeat').innerText = 'Never';
        return;
    }

    // Get the first registered edge runtime ID
    const edgeRuntimeId = devices[0];
    const deviceData = registry[edgeRuntimeId];
    
    // Look up heartbeat
    const heartbeat = heartbeats[edgeRuntimeId];
    const online = heartbeat && (Date.now() - Date.parse(heartbeat.timestamp) < 70000); // 70s threshold

    if (online) {
        pill.className = 'status-pill online';
        pill.querySelector('.status-label').innerText = 'ONLINE';
    } else {
        pill.className = 'status-pill warning';
        pill.querySelector('.status-label').innerText = 'MISSING HEARTBEAT';
    }

    document.getElementById('node-id').innerText = edgeRuntimeId;
    document.getElementById('node-state').innerText = heartbeat ? heartbeat.runtimeState : 'REGISTERED';
    document.getElementById('node-active-model').innerText = heartbeat ? (heartbeat.activePackageId || 'none') : 'none';
    
    if (heartbeat && heartbeat.jvm) {
        document.getElementById('node-memory').innerText = `${heartbeat.jvm.heapUsedMb} MB / ${heartbeat.jvm.heapMaxMb} MB`;
    } else {
        document.getElementById('node-memory').innerText = '-';
    }
    
    if (heartbeat && heartbeat.os) {
        document.getElementById('node-cpu').innerText = `${heartbeat.os.cpuUsagePercent}%`;
    } else {
        document.getElementById('node-cpu').innerText = '-';
    }

    if (heartbeat) {
        const lastHeartbeatTime = new Date(heartbeat.timestamp);
        const diffSeconds = Math.round((Date.now() - lastHeartbeatTime.getTime()) / 1000);
        document.getElementById('node-heartbeat').innerText = diffSeconds < 5 ? 'Just now' : `${diffSeconds}s ago`;
    } else {
        document.getElementById('node-heartbeat').innerText = 'No heartbeat received';
    }

    const activeModelId = heartbeat ? (heartbeat.activePackageId || 'none') : 'none';
    const isLoaded = heartbeat ? (heartbeat.runtimeState === 'ACTIVE' || heartbeat.runtimeState === 'ROLLBACK_ACTIVE') : false;
    updateInferenceFields(activeModelId, isLoaded);
}

// 5. Update active pipeline progress flowchart
function updatePipelineProgress(statusLogs) {
    const container = document.getElementById('pipeline-container');
    const refIdLabel = document.getElementById('pipeline-ref-id');
    
    // Find active deployment (latest reference)
    const refIds = Object.keys(statusLogs).sort((a, b) => b.localeCompare(a));
    if (refIds.length === 0) {
        refIdLabel.innerText = 'No active deployment';
        container.innerHTML = `<div class="pipeline-empty-state">No deployment currently active.</div>`;
        return;
    }

    const activeRef = refIds[0];
    const status = statusLogs[activeRef];

    // Cache non-failed state to identify the point of failure
    if (status !== 'FAILED') {
        lastKnownStates[activeRef] = status;
    }

    refIdLabel.innerText = `Ref ID: ${activeRef}`;

    // Define the sequential steps
    const steps = [
        { name: 'Download Package', desc: 'Fetch pre-signed S3 URL and download archive' },
        { name: 'Verify Checksum', desc: 'Run SHA-256 validation' },
        { name: 'Extract Archive', desc: 'Decompress package ZIP to disk' },
        { name: 'Unload Old Session', desc: 'Gracefully close current JNI session & invoke GC' },
        { name: 'Load New Session', desc: 'Initialize JNI ONNX session & run warm-up inference' },
        { name: 'Active & Promoting', desc: 'Promote active model and clean up LKG' }
    ];

    // Map states to sequence indices
    const stateSequence = {
        'DOWNLOADING': 0,
        'VALIDATING': 1,
        'EXTRACTING': 2,
        'DRAINING': 3,   // Waiting for active inferences to finish before unload
        'UNLOADING': 3,
        'LOADING': 4,
        'WARMUP': 4,     // Running warm-up inference before promoting model to ACTIVE
        'DEPLOYING': 4,  // DEPLOYING is grouped with loading/initializing
        'ACTIVE': 5,
        'SUCCESS': 5
    };

    const currentSeq = stateSequence[status] ?? -1;

    // Determine failed step index if failed
    let failedIndex = -1;
    if (status === 'FAILED') {
        const lastOkState = lastKnownStates[activeRef] || 'DOWNLOADING';
        failedIndex = stateSequence[lastOkState] ?? 0;
    }

    let html = '';

    steps.forEach((step, idx) => {
        let stateClass = '';
        let icon = '○'; // Grey circle

        if (status === 'FAILED') {
            if (idx === failedIndex) {
                stateClass = 'failed';
                icon = '✘'; // Red cross
            } else if (idx < failedIndex) {
                stateClass = 'success';
                icon = '✔'; // Green check
            } else {
                stateClass = '';
                icon = '○'; // Pending
            }
        } else if (status === 'ACTIVE' || status === 'SUCCESS') {
            stateClass = 'success';
            icon = '✔'; // Green check for all on completion
        } else {
            if (idx === currentSeq) {
                stateClass = 'active';
                icon = '➤'; // Yellow blinking arrow
            } else if (idx < currentSeq) {
                stateClass = 'success';
                icon = '✔'; // Green check
            } else {
                stateClass = '';
                icon = '○'; // Pending
            }
        }

        html += `
            <div class="pipeline-step ${stateClass}">
                <span class="step-icon">${icon}</span>
                <div class="step-details">
                    <h3>${step.name}</h3>
                    <p class="text-muted" style="font-size: 0.72rem; margin-top: 2px;">${step.desc}</p>
                </div>
            </div>
        `;
    });

    container.innerHTML = html;
}

// 6. Update deployment history log table
function updateDeploymentHistory(statusLogs, deployments) {
    const tbody = document.getElementById('deployment-history-tbody');
    const refIds = Object.keys(statusLogs).sort((a, b) => b.localeCompare(a));
    
    if (refIds.length === 0) {
        tbody.innerHTML = `<tr><td colspan="4" class="empty-row">No deployments recorded.</td></tr>`;
        return;
    }

    tbody.innerHTML = '';
    refIds.forEach(refId => {
        const status = statusLogs[refId];
        let badgeClass = 'pending';
        if (status === 'ACTIVE' || status === 'SUCCESS') badgeClass = 'success';
        if (status === 'FAILED') badgeClass = 'failed';

        let modelId = 'unknown';
        let mockUrl = '';
        if (deployments[refId]) {
            modelId = deployments[refId].modelId || 'unknown';
            mockUrl = deployments[refId].packageUrl || '';
        } else if (refId === 'DEPLOY-001') {
            modelId = 'motor-power-v1';
            mockUrl = 'https://iconnex-edge-packages-akshay.s3.ap-south-1.amazonaws.com/motor-power-v1/motor-power-v1.zip';
        } else if (refId === 'DEPLOY-002') {
            modelId = 'anomaly-detection-v1';
            mockUrl = 'https://iconnex-edge-packages-akshay.s3.ap-south-1.amazonaws.com/anomaly-detection-v1/anomaly-detection-v1.0.0.zip';
        }

        const row = document.createElement('tr');
        row.innerHTML = `
            <td class="font-mono">${refId}</td>
            <td class="font-mono">${modelId}</td>
            <td><a href="${mockUrl}" target="_blank" style="color:var(--primary-indigo); text-decoration:none;" title="${mockUrl}">${mockUrl.substring(0, 32)}...</a></td>
            <td><span class="status-badge ${badgeClass}">${status}</span></td>
        `;
        tbody.appendChild(row);
    });
}

// ── Interactive Inference Tester Helpers ─────────────────────────────────────
let currentActiveModelId = null;

function updateInferenceFields(activeModelId, isLoaded) {
    if (activeModelId === currentActiveModelId) {
        return; // Prevents losing user inputs on polling ticks
    }
    currentActiveModelId = activeModelId;

    const container = document.getElementById('tester-inputs-container');
    const submitBtn = document.getElementById('btn-submit-inference');

    if (!isLoaded || activeModelId === 'none' || !activeModelId) {
        container.innerHTML = `<div class="loading-state" style="padding: 16px;">No active model loaded on target runtime node.</div>`;
        submitBtn.disabled = true;
        return;
    }

    submitBtn.disabled = false;
    
    if (activeModelId === 'motor-power-v1') {
        container.innerHTML = `
            <div class="tester-tags-grid">
                <div class="tester-tag-card">
                    <span>Test_Reg_1 (Ambient Temp °C)</span>
                    <input type="number" id="tag-Test_Reg_1" value="25.0" step="0.1">
                </div>
                <div class="tester-tag-card">
                    <span>Test_Reg_2 (Motor Temp °C)</span>
                    <input type="number" id="tag-Test_Reg_2" value="60.0" step="0.1">
                </div>
                <div class="tester-tag-card">
                    <span>Test_Reg_3 (Motor Speed RPM)</span>
                    <input type="number" id="tag-Test_Reg_3" value="1500.0" step="1">
                </div>
                <div class="tester-tag-card">
                    <span>Test_Reg_4 (Voltage V)</span>
                    <input type="number" id="tag-Test_Reg_4" value="415.0" step="0.1">
                </div>
                <div class="tester-tag-card">
                    <span>Test_Reg_5 (Current A)</span>
                    <input type="number" id="tag-Test_Reg_5" value="10.0" step="0.1">
                </div>
                <div class="tester-tag-card">
                    <span>Test_Reg_6 (Load %)</span>
                    <input type="number" id="tag-Test_Reg_6" value="75.0" step="0.1">
                </div>
            </div>
        `;
    } else if (activeModelId === 'bearing-anomaly-v1' || activeModelId === 'anomaly-detection-v1') {
        container.innerHTML = `
            <div class="tester-tags-grid">
                <div class="tester-tag-card">
                    <span>Test_Reg_1 (X-Axis Vibration)</span>
                    <input type="number" id="tag-Test_Reg_1" value="0.8" step="0.01">
                </div>
            </div>
        `;
    } else {
        container.innerHTML = `
            <div class="tester-tags-grid">
                <div class="tester-tag-card">
                    <span>Test_Reg_1 (Input Signal)</span>
                    <input type="number" id="tag-Test_Reg_1" value="1.0" step="0.1">
                </div>
            </div>
        `;
    }
}

function detectTargetPlatform() {
    const urlInput = document.getElementById('tester-target-url').value.trim();
    const platformLabel = document.getElementById('tester-platform-label');
    
    if (!urlInput) {
        platformLabel.innerText = 'Platform: -';
        return;
    }
    
    try {
        const url = new URL(urlInput);
        const host = url.hostname;
        if (host === 'localhost' || host === '127.0.0.1') {
            platformLabel.innerText = 'Platform: Laptop (localhost)';
        } else {
            platformLabel.innerText = `Platform: Edge Device (${host})`;
        }
    } catch (e) {
        platformLabel.innerText = 'Platform: Custom Target';
    }
}

async function executeInference() {
    const targetUrl = document.getElementById('tester-target-url').value.trim();
    const apiKey = document.getElementById('tester-api-key').value.trim();
    const resultContainer = document.getElementById('tester-results-container');
    const resultBody = document.getElementById('tester-results-body');
    const latencyLabel = document.getElementById('tester-latency-label');

    if (!targetUrl) {
        alert('Please specify a Target Runtime Node URL.');
        return;
    }

    // Collect tags
    const tags = {};
    const tagInputs = document.querySelectorAll('[id^="tag-"]');
    tagInputs.forEach(input => {
        const tagName = input.id.replace('tag-', '');
        tags[tagName] = parseFloat(input.value) || 0.0;
    });

    const payload = {
        deviceId: "wp500-dashboard-node",
        timestamp: new Date().toISOString(),
        tags: tags
    };

    resultContainer.style.display = 'block';
    resultBody.innerHTML = '<div class="loading-state" style="padding: 10px;">Submitting inference request...</div>';
    latencyLabel.innerText = '0 ms';

    try {
        const response = await fetch(`${targetUrl}/api/v1/inference`, {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                'X-API-Key': apiKey
            },
            body: JSON.stringify(payload)
        });

        if (response.status === 401) {
            resultBody.innerHTML = `
                <div class="result-row" style="color: var(--status-red);">
                    <span>Error</span>
                    <span class="val">401 Unauthorized (Invalid API key)</span>
                </div>
            `;
            return;
        }

        if (!response.ok) {
            const errText = await response.text();
            throw new Error(`HTTP ${response.status}: ${errText || 'Inference failed'}`);
        }

        const data = await response.json();
        const latency = data.latencyMs !== undefined ? data.latencyMs : data.inferenceLatencyMs;
        latencyLabel.innerText = `${latency} ms`;
        
        let html = '';
        const predictions = data.outputs || data.predictions;
        if (predictions) {
            Object.entries(predictions).forEach(([key, val]) => {
                html += `
                    <div class="result-row">
                        <span>${key}</span>
                        <span class="val">${parseFloat(val).toFixed(4)}</span>
                    </div>
                `;
            });
        } else {
            html = '<div class="text-muted">No predictions returned.</div>';
        }
        resultBody.innerHTML = html;

    } catch (err) {
        console.error(err);
        resultBody.innerHTML = `
            <div class="result-row" style="color: var(--status-red); flex-direction: column; gap: 4px;">
                <span>Failed to run inference:</span>
                <span class="val" style="word-break: break-all; font-size: 0.75rem;">${err.message}</span>
            </div>
        `;
    }
}

