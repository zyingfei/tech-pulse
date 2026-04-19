# Proxmox PVE Guest VM Provisioning

This document outlines the standard operating procedure for spinning up isolated Virtual Machines (Guests) on the Proxmox hypervisor (`<HYPERVISOR_HOST>` / `<HYPERVISOR_IP>`). 

We specifically utilize **Ubuntu 24.04 Cloud-Init** instances baked with **UEFI (OVMF)** support to properly isolate TechPulse application workloads (like GitHub Runners, K3s test nodes, and ETL batch processes) away from the hypervisor root filesystem.

## Prerequisites
The user executing this must have their SSH token located at `/root/.ssh/authorized_keys` on the Proxmox host, as it will be securely injected into the child VM during initial bootstrapping.

## The Provisioning Script
To rebuild the `tp-worker-xx` node (VM ID `200`) from scratch, connect to the Proxmox host and execute the following batch logic. This automatically allocates 8GB RAM, 4 CPU cores, and 100GB of Local-LVM disk.

```bash
# 1. Destroy any existing VM with ID 200
qm stop 200; qm destroy 200

# 2. Generate the Cloud-Init Snippet to configure SSH and Guest Agent
mkdir -p /var/lib/vz/snippets 
cat > /var/lib/vz/snippets/tp-cloud-init.yaml <<'EOF'
#cloud-config
package_update: true
packages:
  - qemu-guest-agent
users:
  - name: root
    ssh_authorized_keys:
      - ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAACAQDDeRi... zyingfei@Yingfeis-Mac-mini.local
      - ... (Append all necessary public keys here)
ssh_pwauth: true
disable_root: false
chpasswd:
  list: |
     root:tp-initial-pass
  expire: False
runcmd:
  - systemctl enable --now qemu-guest-agent
  - sed -i 's/^#PermitRootLogin.*/PermitRootLogin yes/' /etc/ssh/sshd_config
  - systemctl restart ssh
EOF

# 3. Create the UEFI VM Framework
> [!WARNING]
> **CRITICAL ARCHITECTURE REQUIREMENT:** You MUST pass `--cpu host` to the VM creation command to natively expose the hypervisor's CPU instruction sets (AVX, AVX2, SSSE3) to the guest OS. 
> Proxmox defaults to the `kvm64` processor layout, which silently drops AVX extensions. If this flag is omitted, modern Python data science pipelines utilizing `numpy`, `polars`, or `pyarrow` will instantly throw `Illegal Instruction (SIGILL)` faults during SIMD vector operations.

qm create 200 --name tp-worker-xx --memory 8192 --net0 virtio,bridge=vmbr0 --bios ovmf --scsihw virtio-scsi-pci --cpu host

# 4. Attach EFI Storage and Disable Pre-Enrolled Keys
qm set 200 --efidisk0 local-lvm:0,pre-enrolled-keys=0

# 5. Import the Ubuntu Cloud Image as the Primary Disk
qm importdisk 200 /var/lib/vz/template/iso/ubuntu-24.04-server-cloudimg-amd64.img local-lvm
qm set 200 --scsi0 local-lvm:vm-200-disk-0

# 6. Map the Cloud-Init ISO and define Boot Order
qm set 200 --ide2 local-lvm:cloudinit
qm set 200 --boot c --bootdisk scsi0
qm set 200 --serial0 socket --vga serial0

# 7. Apply the Cloud-Init Snippet and enable Network Agent
qm set 200 --cicustom 'user=local:snippets/tp-cloud-init.yaml'
qm set 200 --agent 1
qm set 200 --ipconfig0 ip=dhcp

# 8. Scale the disk to 100GB natively
qm resize 200 scsi0 +90G

# 9. Initial Boot
qm start 200
```

## Discovery
Because the VM utilizes `ip=dhcp`, its IP address must be discovered after the initial boot via the QEMU Guest Agent:
```bash
qm guest cmd 200 network-get-interfaces
```
