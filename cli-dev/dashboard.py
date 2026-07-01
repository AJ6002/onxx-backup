import os
import sys
import time
import requests
import msvcrt  # Windows-specific non-blocking keyboard input

from rich.console import Console
from rich.live import Live
from rich.layout import Layout
from rich.panel import Panel
from rich.table import Table
from rich.text import Text
from rich.align import Align
from rich.box import ROUNDED

# Configuration - Default to physical WP500 device IP and port
API_BASE_URL = "http://192.168.1.76:8081/api/v1"
REFRESH_INTERVAL = 0.5 # seconds

console = Console()

def get_metrics():
    """Poll the Edge Runtime metrics endpoint."""
    try:
        response = requests.get(f"{API_BASE_URL}/metrics", timeout=0.8)
        if response.status_code == 200:
            return response.json(), True
    except Exception:
        pass
    return None, False

def get_latest_inference():
    """Poll the latest inference endpoint for inputs and outputs."""
    try:
        response = requests.get(f"{API_BASE_URL}/inference/latest", timeout=0.8)
        if response.status_code == 200:
            return response.json(), True
        elif response.status_code == 204:
            return {"noContent": True}, True
    except Exception:
        pass
    return None, False

def trigger_real_install():
    """Trigger a model package installation using the active DEPLOY-001 reference."""
    payload = {
        "deploymentRefId": "DEPLOY-001"
    }
    try:
        res = requests.post(f"{API_BASE_URL}/deployments/install", json=payload, timeout=1.5)
        if res.status_code == 202:
            return "Install trigger accepted (202)."
        elif res.status_code == 409:
            return "Install trigger rejected (409 Conflict: Install already in progress)."
        else:
            return f"Install trigger failed ({res.status_code})."
    except Exception as e:
        return f"Connection error triggering install: {str(e)}"

def make_layout():
    """Define the Rich TUI layout."""
    layout = Layout()
    layout.split(
        Layout(name="header", size=4),
        Layout(name="body"),
        Layout(name="footer", size=3)
    )
    layout["body"].split_row(
        Layout(name="left", ratio=1),
        Layout(name="right", ratio=1)
    )
    layout["left"].split(
        Layout(name="metrics", ratio=1),
        Layout(name="telemetry", ratio=1)
    )
    layout["right"].split(
        Layout(name="pipeline", ratio=1),
        Layout(name="events", ratio=1)
    )
    return layout

def generate_header(metrics_data, connected):
    """Draw the header panel with connection state and active model status."""
    title = Text("WP500 Edge AI Runtime Monitor", style="bold cyan")
    
    if not connected or not metrics_data:
        status_text = Text("● DISCONNECTED", style="bold red")
        model_text = Text("Model: N/A", style="dim")
        state_text = Text("State: UNKNOWN", style="dim")
    else:
        status_text = Text("● CONNECTED", style="bold green")
        model_id = metrics_data.get("activeModelId", "none")
        model_text = Text(f"Model: {model_id}", style="bold yellow" if model_id != "none" else "dim")
        
        state = metrics_data.get("runtimeState", "UNREGISTERED")
        state_colors = {
            "ACTIVE": "bold green",
            "DOWNLOADING": "bold yellow",
            "VALIDATING": "bold yellow",
            "DEGRADED": "bold red",
            "ROLLBACK_ACTIVE": "bold magenta",
        }
        state_text = Text(f"State: {state}", style=state_colors.get(state, "bold white"))

    grid = Table.grid(expand=True)
    grid.add_column(justify="left", ratio=2)
    grid.add_column(justify="right", ratio=1)
    grid.add_row(title, status_text)
    grid.add_row(model_text, state_text)

    return Panel(grid, box=ROUNDED, border_style="cyan")

def generate_metrics_table(metrics_data, connected):
    """Draw a table of cumulative API hits."""
    table = Table(box=ROUNDED, expand=True, border_style="blue")
    table.add_column("Endpoint / Process", style="bold white")
    table.add_column("Total Hits", justify="center")
    table.add_column("Success", justify="center", style="green")
    table.add_column("Failed", justify="center", style="red")

    if connected and metrics_data:
        table.add_row("Health (/api/v1/health)", str(metrics_data.get("healthHits", 0)), "-", "-")
        table.add_row("Install (/api/v1/deployments/install)", str(metrics_data.get("installHits", 0)), str(metrics_data.get("installSuccess", 0)), str(metrics_data.get("installFailed", 0)))
        table.add_row("Inference (/api/v1/inference)", str(metrics_data.get("inferenceHits", 0)), str(metrics_data.get("inferenceSuccess", 0)), str(metrics_data.get("inferenceFailed", 0)))
    else:
        table.add_row("Health (/api/v1/health)", "0", "0", "0")
        table.add_row("Install (/api/v1/deployments/install)", "0", "0", "0")
        table.add_row("Inference (/api/v1/inference)", "0", "0", "0")

    return Panel(table, title="API Access Statistics", border_style="blue")

def generate_telemetry_panel(inf_data, connected):
    """Draw the real-time PLC telemetry inputs and model prediction outputs."""
    table = Table(box=ROUNDED, expand=True, border_style="green")
    table.add_column("PLC Tag Source", style="bold yellow")
    table.add_column("Model Feature Input", style="bold cyan")
    table.add_column("Live Value", justify="right", style="bold green")

    # If disconnected or no content yet
    if not connected or not inf_data or "noContent" in inf_data:
        table.add_row("N/A", "N/A", "Waiting...")
        return Panel(table, title="Live PLC Telemetry & Predictions", border_style="green")

    # Fill table with inputs
    inputs = inf_data.get("inputs", {})
    if inputs:
        # We know the mapping based on staging
        tag_mappings = {
            "Temperature": "ambient_temperature_c",
            "SideA_Pressure1": "motor_temperature_c",
            "SideA_TotElectronic": "motor_speed_rpm",
            "SideA_Pressure2": "motor_voltage_v",
            "SideA_Amount": "motor_current_a",
            "SideA_Quantity": "motor_load_percent",
            # Fallbacks for staging test registers
            "Test_Reg_1": "ambient_temperature_c",
            "Test_Reg_2": "motor_temperature_c",
            "Test_Reg_3": "motor_speed_rpm",
            "Test_Reg_4": "motor_voltage_v",
            "Test_Reg_5": "motor_current_a",
            "Test_Reg_6": "motor_load_percent"
        }
        
        # Create inverse mapping to find source tag easily
        inverse_mappings = {v: k for k, v in tag_mappings.items()}

        for feature, val in inputs.items():
            source_tag = inverse_mappings.get(feature, "Unknown Tag")
            # Format unit labels
            unit = ""
            if "temp" in feature: unit = " °C"
            elif "rpm" in feature: unit = " RPM"
            elif "_v" in feature: unit = " V"
            elif "_a" in feature: unit = " A"
            elif "percent" in feature: unit = " %"
            table.add_row(source_tag, feature, f"{val:.2f}{unit}")
    else:
        table.add_row("No inputs in active inference frame", "-", "-")

    # Add prediction output section
    table.add_section()
    outputs = inf_data.get("outputs", {})
    for out_name, out_val in outputs.items():
        table.add_row("AI_Motor_Power_Output", "Prediction Output", f"{out_val:.4f} W", style="bold magenta")
    
    latency = inf_data.get("latencyMs", 0)
    table.add_row("Inference Engine Latency", "Performance", f"{latency} ms", style="dim cyan")

    return Panel(table, title="Live PLC Telemetry & Predictions", border_style="green")

def generate_pipeline_panel(metrics_data, connected):
    """Render a visual pipeline of the package installer flow."""
    steps = [
        ("Download Package", ["DOWNLOADING"]),
        ("Verify SHA-256 Checksum", ["VALIDATING"]),
        ("Extract Archive", []),  
        ("Load ONNX Session", []), 
        ("Active Inference", ["ACTIVE", "ROLLBACK_ACTIVE"])
    ]

    state = metrics_data.get("runtimeState", "UNREGISTERED") if connected and metrics_data else "UNREGISTERED"
    
    grid = Table.grid(expand=True, padding=(0, 1))
    grid.add_column(width=4)
    grid.add_column()

    current_idx = -1
    if state == "DOWNLOADING":
        current_idx = 0
    elif state == "VALIDATING":
        current_idx = 1
    elif state in ["ACTIVE", "ROLLBACK_ACTIVE"]:
        current_idx = 4 

    for idx, (name, match_states) in enumerate(steps):
        if idx < current_idx or (current_idx == -1 and state in ["ACTIVE", "ROLLBACK_ACTIVE"]):
            symbol = Text("✔", style="bold green")
            label = Text(name, style="green")
        elif idx == current_idx:
            symbol = Text("➤", style="bold blink yellow")
            label = Text(f"{name} (In Progress...)", style="bold yellow")
        else:
            symbol = Text("○", style="dim")
            label = Text(name, style="dim")

        if state == "DEGRADED" and idx == current_idx:
            symbol = Text("✘", style="bold red")
            label = Text(f"{name} (Failed)", style="bold red")

        grid.add_row(symbol, label)

    return Panel(grid, title="Deployment Pipeline Flowchart", border_style="yellow")

def generate_events_panel(metrics_data, connected):
    """Draw a scrolling feed of recent logs/events from the actual API metrics response."""
    feed = Text()
    
    if connected and metrics_data:
        events = metrics_data.get("recentEvents", [])
        if events:
            for event in events[-8:]: # Show last 8 events
                # Color code depending on keywords
                style = "white"
                if "failed" in event.lower() or "error" in event.lower():
                    style = "bold red"
                elif "warn" in event.lower():
                    style = "bold yellow"
                elif "success" in event.lower() or "activated" in event.lower():
                    style = "bold green"
                elif "registration" in event.lower():
                    style = "cyan"
                
                # Check for standard timestamp prefix
                if " - " in event:
                    parts = event.split(" - ", 1)
                    feed.append(f"• {parts[0]} - ", style="dim")
                    feed.append(f"{parts[1]}\n", style=style)
                else:
                    feed.append(f"• {event}\n", style=style)
        else:
            feed.append("No events recorded yet.\n", style="dim")
    else:
        feed.append("Disconnected from Edge Runtime server.\n", style="bold red")

    return Panel(feed, title="Process Activity Feed Log (Filtered Events)", border_style="magenta")

def generate_footer(action_msg=""):
    """Draw the quick actions footer."""
    actions = Text.assemble(
        (" [q] Quit ", "bold red"), " | ",
        (" [r] Force Refresh ", "bold cyan"), " | ",
        (" [i] Install DEPLOY-001 (Staging Package) ", "bold yellow")
    )
    if action_msg:
        actions.append(f"\nFeedback: {action_msg}", style="bold blink green")
    return Panel(Align.center(actions), box=ROUNDED, border_style="cyan")

def main():
    os.system('cls' if os.name == 'nt' else 'clear')
    
    layout = make_layout()
    feedback_msg = ""
    
    with Live(layout, refresh_per_second=4, screen=True) as live:
        while True:
            # Poll Metrics
            metrics_data, connected = get_metrics()
            # Poll latest inference mapping
            inf_data, _ = get_latest_inference()

            # Process non-blocking keyboard input
            if msvcrt.kbhit():
                key = msvcrt.getch().decode('utf-8', errors='ignore').lower()
                if key == 'q':
                    break
                elif key == 'r':
                    feedback_msg = "Forced refresh triggered."
                elif key == 'i':
                    feedback_msg = trigger_real_install()
            
            # Update Layout Panels
            layout["header"].update(generate_header(metrics_data, connected))
            layout["metrics"].update(generate_metrics_table(metrics_data, connected))
            layout["telemetry"].update(generate_telemetry_panel(inf_data, connected))
            layout["pipeline"].update(generate_pipeline_panel(metrics_data, connected))
            layout["events"].update(generate_events_panel(metrics_data, connected))
            layout["footer"].update(generate_footer(feedback_msg))
            
            # Reset feedback message after one display cycle
            if feedback_msg:
                time.sleep(0.4)
                feedback_msg = ""
            
            time.sleep(REFRESH_INTERVAL)

if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    console.print("\n[bold red]Dashboard terminated.[/bold red]")
