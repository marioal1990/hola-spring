# hola-spring

App Spring Boot mínima para aprender Kubernetes paso a paso con un cluster local de [kind](https://kind.sigs.k8s.io/).

El endpoint `/hello` responde con el **nombre del pod** que atendió la petición. Así se puede ver el balanceo de carga entre réplicas y los rolling updates.

```
Hola desde hola-spring-7c9d8f6b5-x2k4p (v1)
```

## Stack

| Componente | Versión |
|---|---|
| Java | 21 (Eclipse Temurin) |
| Spring Boot | 4.2.0 (Web MVC + Actuator) |
| Build | Maven Wrapper (`./mvnw`) |
| Contenedor | Docker (multi-stage) |
| Cluster local | kind (1 control plane + 2 workers) |

## Estructura

```
hola-spring/
├── src/main/java/cl/mycroft/holaspring/
│   ├── HolaSpringApplication.java
│   └── controller/HolaController.java   # GET /hello
├── src/main/resources/application.properties
├── k8s/
│   ├── deployment.yaml                  # 3 réplicas de la app
│   └── service.yaml                     # ClusterIP que balancea entre los pods
├── kind-config.yaml                     # topología del cluster local
├── Dockerfile
└── pom.xml
```

## Puertos y rutas

La app escucha en el puerto **8888** con context path **`/hola-spring`** (ver `application.properties`).

| Dónde | Valor |
|---|---|
| `server.port` (Spring) | `8888` |
| `server.servlet.context-path` | `/hola-spring` |
| `containerPort` (Deployment) | `8888` |
| `targetPort` (Service) | `8888` |
| `port` (Service) | `80` |

> El `containerPort` del Deployment y el `targetPort` del Service **deben coincidir** con `server.port`. Si no coinciden, el Service muestra endpoints pero las peticiones fallan con *connection refused*.

URL completa dentro del cluster: `http://hola-spring/hola-spring/hello`

---

## 0. Prerrequisitos

- **Docker Desktop** abierto y corriendo.
- **kubectl** y **kind**.

Verificar:

```bash
docker version
kubectl version --client
kind version
```

### Instalar kind y kubectl sin Homebrew

El bloque detecta el sistema operativo y la arquitectura (Intel → `amd64`, Apple Silicon → `arm64`):

```bash
OS=$(uname -s | tr '[:upper:]' '[:lower:]')
ARCH=$(uname -m); [ "$ARCH" = "x86_64" ] && ARCH=amd64; [ "$ARCH" = "aarch64" ] && ARCH=arm64

# kind
curl -Lo ./kind "https://github.com/kubernetes-sigs/kind/releases/latest/download/kind-${OS}-${ARCH}"
chmod +x ./kind && sudo mv ./kind /usr/local/bin/kind

# kubectl
curl -LO "https://dl.k8s.io/release/$(curl -Ls https://dl.k8s.io/release/stable.txt)/bin/${OS}/${ARCH}/kubectl"
chmod +x ./kubectl && sudo mv ./kubectl /usr/local/bin/kubectl
```

Con Homebrew es simplemente `brew install kind kubectl`.

---

## 1. Probar la app en local

```bash
./mvnw spring-boot:run
curl http://localhost:8888/hola-spring/hello
```

## 2. Construir la imagen Docker

```bash
docker build -t hola-spring:1.0 .
docker images | grep hola-spring
```

El `Dockerfile` es multi-stage: compila con el JDK y deja solo el JRE en la imagen final, más liviana.

## 3. Crear el cluster con kind

```bash
kind create cluster --name aprendiendo --config kind-config.yaml
kubectl get nodes
```

Deben aparecer 3 nodos en estado `Ready`:

```
aprendiendo-control-plane   Ready   control-plane
aprendiendo-worker          Ready   <none>
aprendiendo-worker2         Ready   <none>
```

`kind-config.yaml` **no es un manifiesto de Kubernetes**: lo lee kind solo al crear el cluster y define cuántos nodos tendrá. Cada nodo es un contenedor Docker (`docker ps`).

## 4. Cargar la imagen en el cluster

Los nodos de kind tienen su propio runtime y **no ven las imágenes del Docker local**, así que hay que cargarlas:

```bash
kind load docker-image hola-spring:1.0 --name aprendiendo
```

Verificar que quedó dentro de un nodo:

```bash
docker exec aprendiendo-worker crictl images | grep hola-spring
```

> En un cluster real no se usa `kind load`: la imagen se sube a un registry (ECR, Artifact Registry, Docker Hub) y el cluster la descarga.

## 5. Desplegar

```bash
kubectl apply -f k8s/
kubectl get deploy,rs,pods,svc
```

Qué se crea:

| Recurso | Rol |
|---|---|
| **Deployment** `hola-spring` | Declara que se quieren 3 réplicas de la imagen |
| **ReplicaSet** | Lo crea el Deployment; mantiene la cantidad de pods |
| **Pods** (×3) | Los contenedores corriendo, repartidos entre los workers |
| **Service** `hola-spring` | IP y nombre DNS fijos que balancean entre los pods |

El Service encuentra los pods **por labels** (`app: hola-spring`), no por nombre. Los pods mueren y nacen con nombres e IPs nuevos, pero la label se mantiene.

## 6. Verificar que el Service encontró los pods

```bash
kubectl get endpointslices -l kubernetes.io/service-name=hola-spring
kubectl get pods -o wide
```

Deben aparecer 3 IPs, una por pod. Cada nodo tiene su propio rango (`10.244.1.x`, `10.244.2.x`), así que la IP indica en qué worker corre cada pod.

> `kubectl get endpoints` también funciona, pero desde Kubernetes 1.33 muestra un warning de deprecación. Si la lista sale **vacía**, ningún pod está `Ready`: revisar la sección [Problemas comunes](#problemas-comunes).

## 7. Probar el balanceo de carga

Desde un pod temporal dentro del cluster:

```bash
kubectl run curl --rm -it --image=curlimages/curl -- sh
```

Ya dentro del pod:

```sh
for i in $(seq 1 10); do curl -s http://hola-spring/hola-spring/hello; done
exit
```

Las respuestas deben alternar entre distintos pods. El nombre del pod tiene tres partes: `hola-spring` (Deployment), `7c9d8f6b5` (ReplicaSet) y `x2k4p` (pod).

Desde el navegador, con `port-forward` (se conecta a **un solo pod**, así que aquí no se ve el balanceo):

```bash
kubectl port-forward svc/hola-spring 8080:80
# http://localhost:8080/hola-spring/hello
```

## 8. Rolling update y rollback

Construir y cargar una nueva versión:

```bash
docker build -t hola-spring:2.0 .
kind load docker-image hola-spring:2.0 --name aprendiendo
```

En `k8s/deployment.yaml`, cambiar `image: hola-spring:2.0` y `APP_VERSION` a `"v2"`. Luego:

```bash
kubectl apply -f k8s/deployment.yaml
kubectl rollout status deployment/hola-spring
kubectl get rs        # el ReplicaSet viejo queda en 0, el nuevo en 3
```

Kubernetes sube los pods v2 mientras baja los v1, sin cortar el servicio. Para volver atrás:

```bash
kubectl rollout history deployment/hola-spring
kubectl rollout undo deployment/hola-spring
```

El ReplicaSet anterior se conserva justamente para que el rollback sea inmediato.

## 9. Limpieza

```bash
kubectl delete -f k8s/                     # borra la app
kind delete cluster --name aprendiendo     # borra el cluster completo
```

---

## Comandos útiles

```bash
kubectl get <recurso>                  # listar: pods, deploy, rs, svc, nodes
kubectl describe <recurso> <nombre>    # detalle + Events (clave para debuggear)
kubectl logs <pod> [-f]                # logs de la app
kubectl exec -it <pod> -- sh           # entrar al contenedor
kubectl scale deployment hola-spring --replicas=5
kubectl rollout restart deployment/hola-spring   # recrea los pods
kubectl get pods -w                    # observar cambios en vivo
```

## Problemas comunes

| Síntoma | Causa | Solución |
|---|---|---|
| `zsh: command not found: kind` | kind no está instalado o no está en el PATH | Ver [Prerrequisitos](#0-prerrequisitos) |
| `ERROR: no nodes found for cluster "aprendiendo"` | El cluster no existe o tiene otro nombre | `kind get clusters`; crearlo con el paso 3 |
| `image: "hola-spring:1.0" not present locally` | Falló el `docker build` o el tag es otro | `docker images \| grep hola-spring` |
| `ctr: content digest ... not found` | Docker Desktop con *containerd image store* | `docker save hola-spring:1.0 -o hola-spring.tar` y `kind load image-archive hola-spring.tar --name aprendiendo` |
| Pods en `ErrImagePull` / `ImagePullBackOff` | La imagen no está cargada en los nodos | Paso 4 y luego `kubectl rollout restart deployment/hola-spring` |
| Pods en `CrashLoopBackOff` | La app arranca y se cae | `kubectl logs <pod>` |
| Pods en `Pending` | No hay nodo disponible o faltan recursos | `kubectl describe pod <pod>`, sección Events |
| Endpoints vacíos | Ningún pod está `Ready` o las labels no coinciden | `kubectl get pods -l app=hola-spring --show-labels` |
| Endpoints OK pero `curl` falla | `targetPort` distinto de `server.port`, o falta el context path | Ver [Puertos y rutas](#puertos-y-rutas) |
| Cluster no responde tras reiniciar el Mac | Los contenedores de kind quedaron detenidos | `docker start aprendiendo-control-plane aprendiendo-worker aprendiendo-worker2` |

## Conceptos clave

- **Declarativo**: se describe el estado deseado en YAML (`kubectl apply`) y Kubernetes se encarga de alcanzarlo.
- **Reconciliación**: cada controller compara en un loop el estado deseado (*spec*, guardado en etcd) con el real (*status*) y corrige la diferencia.
  - El **ReplicaSet** reconcilia *cuántos* pods hay.
  - El **scheduler** reconcilia *dónde* va cada pod.
  - El **kubelet** reconcilia *qué corre* en su nodo.
- **Pending**: el pod existe como objeto, pero todavía no corre en ningún nodo.
- **Pods desechables**: lo que perdura es el Deployment; los pods se recrean con otro nombre y otra IP.
- **Si cae el control plane**: los pods siguen corriendo y atendiendo tráfico, pero no se puede desplegar, escalar ni recuperar de fallas de nodos.

## Próximos pasos

- [ ] Paso 3: probes de Actuator (liveness/readiness), ConfigMap, Secret, requests/limits
- [ ] Paso 4: Namespaces e Ingress
- [ ] Paso 5: Persistencia con PVC y StatefulSet (PostgreSQL)
- [ ] Paso 6: Job y CronJob
- [ ] Paso 7: Helm y Kustomize
- [ ] Paso 8: HPA, operación y debugging
- [ ] Paso 9: EKS / GKE
