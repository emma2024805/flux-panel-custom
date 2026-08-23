// Command entrypool is a small client-side TCP entry-pool proxy.
// The configuration URL is used only for control/configuration. Business
// connections are dialled directly to one selected entry VPS.
package main

import (
	"crypto/tls"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"math/rand"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

type apiResponse struct {
	Code int             `json:"code"`
	Msg  string          `json:"msg"`
	Data poolConfig      `json:"data"`
}

type poolConfig struct {
	Strategy       string  `json:"strategy"`
	Protocol       string  `json:"protocol"`
	RefreshSeconds int     `json:"refreshSeconds"`
	Entries        []entry `json:"entries"`
}

type entry struct {
	Name   string `json:"name"`
	Host   string `json:"host"`
	Port   int    `json:"port"`
	Weight int    `json:"weight"`
}

type pool struct {
	mu      sync.RWMutex
	config  poolConfig
	cursor  int
	random  *rand.Rand
}

func (p *pool) replace(cfg poolConfig) {
	p.mu.Lock()
	defer p.mu.Unlock()
	for i := range cfg.Entries {
		if cfg.Entries[i].Weight < 1 {
			cfg.Entries[i].Weight = 1
		}
	}
	p.config = cfg
	if p.cursor >= len(cfg.Entries) {
		p.cursor = 0
	}
}

func (p *pool) candidates() []entry {
	p.mu.Lock()
	defer p.mu.Unlock()
	if len(p.config.Entries) == 0 {
		return nil
	}
	result := make([]entry, 0, len(p.config.Entries))
	if p.config.Strategy == "weighted" {
		// Weighted random order; the selected entry is first and the rest are
		// fallback candidates for a failed new connection.
		selected := weightedPick(p.config.Entries, p.random.Float64())
		result = append(result, selected)
		for _, item := range p.config.Entries {
			if item.Host != selected.Host || item.Port != selected.Port {
				result = append(result, item)
			}
		}
		return result
	}
	if p.config.Strategy == "failover" {
		// 主备模式固定使用第一个入口，只有连接失败时才尝试后备入口。
		result = append(result, p.config.Entries[0])
		result = append(result, p.config.Entries[1:]...)
		return result
	}
	// round_robin is the default for direct entry pools: each new local
	// connection advances to the next entry, while a failed dial falls back.
	for i := 0; i < len(p.config.Entries); i++ {
		result = append(result, p.config.Entries[(p.cursor+i)%len(p.config.Entries)])
	}
	p.cursor = (p.cursor + 1) % len(p.config.Entries)
	return result
}

func weightedPick(entries []entry, value float64) entry {
	total := 0
	for _, item := range entries {
		total += item.Weight
	}
	if total <= 0 {
		return entries[0]
	}
	point := int(value * float64(total))
	for _, item := range entries {
		point -= item.Weight
		if point < 0 {
			return item
		}
	}
	return entries[len(entries)-1]
}

func fetch(client *http.Client, url string) (poolConfig, error) {
	response, err := client.Get(url)
	if err != nil {
		return poolConfig{}, err
	}
	defer response.Body.Close()
	if response.StatusCode/100 != 2 {
		return poolConfig{}, fmt.Errorf("配置接口返回 HTTP %s", response.Status)
	}
	var payload apiResponse
	if err := json.NewDecoder(response.Body).Decode(&payload); err != nil {
		return poolConfig{}, err
	}
	if payload.Code != 0 {
		return poolConfig{}, fmt.Errorf("配置接口失败: %s", payload.Msg)
	}
	if len(payload.Data.Entries) == 0 {
		return poolConfig{}, fmt.Errorf("配置中没有在线入口")
	}
	return payload.Data, nil
}

func dial(item entry, protocol string) (net.Conn, error) {
	address := net.JoinHostPort(item.Host, fmt.Sprint(item.Port))
	if strings.EqualFold(protocol, "tls") || strings.EqualFold(protocol, "mtls") {
		return tls.DialWithDialer(&net.Dialer{Timeout: 8 * time.Second}, "tcp", address, &tls.Config{
			InsecureSkipVerify: true, // the pool may contain IP-only node addresses
		})
	}
	return net.DialTimeout("tcp", address, 8*time.Second)
}

func proxy(local net.Conn, nodes []entry, protocol string) {
	defer local.Close()
	var remote net.Conn
	var err error
	for _, item := range nodes {
		remote, err = dial(item, protocol)
		if err == nil {
			log.Printf("新连接已选择入口 %s (%s)", item.Name, net.JoinHostPort(item.Host, fmt.Sprint(item.Port)))
			break
		}
	}
	if err != nil {
		log.Printf("入口池连接失败: %v", err)
		return
	}
	defer remote.Close()
	go func() { _, _ = io.Copy(remote, local); _ = remote.Close() }()
	_, _ = io.Copy(local, remote)
}

func main() {
	configURL := flag.String("config-url", "", "入口池配置地址")
	listen := flag.String("listen", "127.0.0.1:10000", "本地监听地址")
	refresh := flag.Duration("refresh", 30*time.Second, "配置刷新周期")
	flag.Parse()
	if strings.TrimSpace(*configURL) == "" {
		log.Fatal("必须提供 -config-url")
	}

	client := &http.Client{Timeout: 10 * time.Second}
	state := &pool{random: rand.New(rand.NewSource(time.Now().UnixNano()))}
	load := func() {
		cfg, err := fetch(client, *configURL)
		if err != nil {
			log.Printf("刷新入口池失败: %v", err)
			return
		}
		state.replace(cfg)
		log.Printf("入口池已刷新: %d 个入口, 策略=%s, 协议=%s", len(cfg.Entries), cfg.Strategy, cfg.Protocol)
	}
	load()
	ticker := time.NewTicker(*refresh)
	defer ticker.Stop()
	go func() {
		for range ticker.C {
			load()
		}
	}()

	listener, err := net.Listen("tcp", *listen)
	if err != nil {
		log.Fatal(err)
	}
	defer listener.Close()
	log.Printf("入口池客户端监听 %s", *listen)
	for {
		connection, err := listener.Accept()
		if err != nil {
			log.Printf("接受连接失败: %v", err)
			continue
		}
		state.mu.RLock()
		protocol := state.config.Protocol
		state.mu.RUnlock()
		go proxy(connection, state.candidates(), protocol)
	}
}
